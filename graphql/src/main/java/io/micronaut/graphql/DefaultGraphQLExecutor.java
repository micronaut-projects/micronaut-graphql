/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.graphql;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.GraphQLContext;
import graphql.GraphqlErrorBuilder;
import graphql.introspection.Introspection;
import graphql.language.OperationDefinition;
import graphql.parser.ParserOptions;
import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanProvider;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.graphql.security.GraphQLRolesResolver;
import io.micronaut.core.order.OrderUtil;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.context.ServerRequestContext;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.scheduling.TaskExecutors;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.dataloader.DataLoaderRegistry;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The default {@link GraphQLExecutor}.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Singleton
@SuppressWarnings("deprecation")
public class DefaultGraphQLExecutor implements GraphQLExecutor, AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(DefaultGraphQLExecutor.class);
    private static final long CLOSE_POLL_NANOS = TimeUnit.MICROSECONDS.toNanos(100);
    /**
     * Completes each result that closing ends on a virtual thread of its own: its callbacks may
     * wait for another result, and many of them must not each need a native thread.
     */
    private static final Executor SHUTDOWN_COMPLETER = task -> Thread.ofVirtual().name("graphql-shutdown-completer").start(task);
    /**
     * Starts an operation that has a deadline, on a virtual thread of its own.
     */
    private static final Executor EXECUTION_STARTER = task -> Thread.ofVirtual().name("graphql-execution").start(task);

    /**
     * Completes the results that closing ends, for tests.
     */
    volatile Executor shutdownCompleter = SHUTDOWN_COMPLETER;

    private final BeanContext beanContext;
    private final List<GraphQLInterceptor> interceptors;
    private final GraphQLExecutionInputCustomizer executionInputCustomizer;
    private final OperationDataLoaderSupport dataLoaderSupport;
    private final GraphQLExecutionConfiguration configuration;
    private final @Nullable GraphQLRolesResolver rolesResolver;
    private final GraphQLErrorMapper errorMapper;
    private final @Nullable ParserOptions parserOptions;
    private final Executor timeoutExecutor;
    /**
     * The result of each operation in flight, by its input, which closing the executor completes
     * and cancels.
     */
    private final Map<ExecutionInput, CompletableFuture<ExecutionResult>> inFlight = new ConcurrentHashMap<>();
    private volatile @Nullable GraphQL graphQL;
    private volatile @Nullable Boolean refreshable;
    private final Object timeoutLock = new Object();
    private volatile @Nullable TimeoutSweeper timeoutSweeper;
    private volatile boolean closed;

    /**
     * Default constructor.
     *
     * @param beanContext              the bean context the {@link GraphQL} bean is resolved from
     * @param interceptors             the interceptors
     * @param exceptionResolvers       the exception resolvers
     * @param executionInputCustomizer the legacy execution input customizer
     * @param dataLoaderRegistry       the data loader registry, if any
     * @param dataLoaderRegistrars     the registrars that add data loaders to each request's registry
     * @param configuration            the execution configuration
     */
    public DefaultGraphQLExecutor(BeanContext beanContext,
                                  List<GraphQLInterceptor> interceptors,
                                  List<GraphQLExceptionResolver> exceptionResolvers,
                                  GraphQLExecutionInputCustomizer executionInputCustomizer,
                                  @Nullable BeanProvider<DataLoaderRegistry> dataLoaderRegistry,
                                  List<DataLoaderRegistrar> dataLoaderRegistrars,
                                  GraphQLExecutionConfiguration configuration) {
        this(beanContext, interceptors, exceptionResolvers, executionInputCustomizer, dataLoaderRegistry, dataLoaderRegistrars,
                configuration, null, null);
    }

    /**
     * @param beanContext              the bean context the {@link GraphQL} bean is resolved from
     * @param interceptors             the interceptors
     * @param exceptionResolvers       the exception resolvers
     * @param executionInputCustomizer the legacy execution input customizer
     * @param dataLoaderRegistry       the data loader registry, if any
     * @param dataLoaderRegistrars     the registrars that add data loaders to each request's registry
     * @param configuration            the execution configuration
     * @param rolesResolver            finds the roles of a request's user, for introspection roles
     * @since 6.0.0
     */
    public DefaultGraphQLExecutor(BeanContext beanContext,
                                  List<GraphQLInterceptor> interceptors,
                                  List<GraphQLExceptionResolver> exceptionResolvers,
                                  GraphQLExecutionInputCustomizer executionInputCustomizer,
                                  @Nullable BeanProvider<DataLoaderRegistry> dataLoaderRegistry,
                                  List<DataLoaderRegistrar> dataLoaderRegistrars,
                                  GraphQLExecutionConfiguration configuration,
                                  @Nullable GraphQLRolesResolver rolesResolver) {
        this(beanContext, interceptors, exceptionResolvers, executionInputCustomizer, dataLoaderRegistry, dataLoaderRegistrars,
                configuration, rolesResolver, null);
    }

    /**
     * @param beanContext              the bean context the {@link GraphQL} bean is resolved from
     * @param interceptors             the interceptors
     * @param exceptionResolvers       the exception resolvers
     * @param executionInputCustomizer the legacy execution input customizer
     * @param dataLoaderRegistry       the data loader registry, if any
     * @param dataLoaderRegistrars     the registrars that add data loaders to each request's registry
     * @param configuration            the execution configuration
     * @param rolesResolver            finds the roles of a request's user, for introspection roles
     * @param timeoutExecutor          the executor that completes and cancels operations on timeout
     * @since 6.0.0
     */
    @Inject
    public DefaultGraphQLExecutor(BeanContext beanContext,
                                  List<GraphQLInterceptor> interceptors,
                                  List<GraphQLExceptionResolver> exceptionResolvers,
                                  GraphQLExecutionInputCustomizer executionInputCustomizer,
                                  @Nullable BeanProvider<DataLoaderRegistry> dataLoaderRegistry,
                                  List<DataLoaderRegistrar> dataLoaderRegistrars,
                                  GraphQLExecutionConfiguration configuration,
                                  @Nullable GraphQLRolesResolver rolesResolver,
                                  @Nullable @Named(TaskExecutors.BLOCKING) ExecutorService timeoutExecutor) {
        GraphQLExecutionConfiguration.IntrospectionConfiguration introspection = configuration.getIntrospection();
        if (introspection.isEnabled() && !introspection.getRoles().isEmpty() && rolesResolver == null) {
            // introspection would be open to anyone, unlike what the configuration says
            throw new ConfigurationException("graphql.execution.introspection.roles is set, but no bean finds the roles of a"
                    + " request's user. Add Micronaut Security, or a bean of type " + GraphQLRolesResolver.class.getName());
        }
        this.rolesResolver = rolesResolver;
        this.beanContext = beanContext;
        this.interceptors = sorted(interceptors);
        this.executionInputCustomizer = executionInputCustomizer;
        this.dataLoaderSupport = new OperationDataLoaderSupport(beanContext, dataLoaderRegistry, dataLoaderRegistrars);
        this.configuration = configuration;
        this.errorMapper = new GraphQLErrorMapper(sorted(exceptionResolvers), configuration.getErrors());
        Integer maxTokens = configuration.getLimits().getMaxTokens();
        this.parserOptions = maxTokens == null ? null : ParserOptions.getDefaultOperationParserOptions().transform(b -> b.maxTokens(maxTokens));
        this.timeoutExecutor = timeoutExecutor != null ? timeoutExecutor : TimeoutSweeper.defaultCompleter();
    }

    /**
     * @return the parser options documents are parsed with
     */
    ParserOptions getParserOptions() {
        return parserOptions == null ? ParserOptions.getDefaultOperationParserOptions() : parserOptions;
    }

    @Override
    public CompletionStage<ExecutionResult> execute(GraphQLRequest request) {
        if (interceptors.isEmpty()) {
            return proceed(0, request, request.getAllowedOperations(), null);
        }
        // an interceptor may return a stage that depends on the one that Chain.proceed returned,
        // e.g. with thenApply, which cancelling does not cancel: cancelling the result cancels
        // every stage that Chain.proceed returned as well, and stops one it has not yet returned
        Proceeded proceeded = new Proceeded();
        CompletionStage<ExecutionResult> stage = proceed(0, request, request.getAllowedOperations(), proceeded);
        CompletableFuture<ExecutionResult> result = new CompletableFuture<>();
        stage.whenComplete((executionResult, e) -> complete(result, executionResult, e));
        result.whenComplete((r, e) -> {
            if (e instanceof CancellationException) {
                cancelQuietly(stage);
                proceeded.cancel();
            }
        });
        return result;
    }

    /**
     * Passes a request to the next interceptor, or executes it after the last. The operation
     * types a request may execute can only narrow along the chain: an interceptor that passes on
     * a request of its own, built without {@link GraphQLRequest#mutate()}, keeps the restriction
     * of the request it received, such as the query-only restriction of a GET request.
     */
    private CompletionStage<ExecutionResult> proceed(int index, GraphQLRequest request, Set<OperationDefinition.Operation> allowed,
                                                     @Nullable Proceeded proceeded) {
        GraphQLRequest restricted;
        try {
            restricted = restrict(request, allowed);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        if (restricted == null) {
            return CompletableFuture.completedFuture(GraphQLErrorMapper.notExecuted(GraphQLErrorType.OPERATION_NOT_ALLOWED,
                    "This request cannot execute any operation"));
        }
        if (index == interceptors.size()) {
            return executeRequest(restricted);
        }
        Set<OperationDefinition.Operation> restrictedOperations = restricted.getAllowedOperations();
        try {
            return interceptors.get(index).intercept(restricted, next -> {
                if (proceeded == null) {
                    return proceed(index + 1, next, restrictedOperations, null);
                }
                if (proceeded.isCancelled()) {
                    // the result was cancelled before the interceptor proceeded
                    return CompletableFuture.failedFuture(new CancellationException("The operation was cancelled"));
                }
                CompletionStage<ExecutionResult> stage = proceed(index + 1, next, restrictedOperations, proceeded);
                proceeded.add(stage);
                return stage;
            });
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /**
     * @return the request, allowed only the operation types that both it and {@code allowed}
     * allow, or {@code null} when they have none in common
     */
    private static @Nullable GraphQLRequest restrict(GraphQLRequest request, Set<OperationDefinition.Operation> allowed) {
        Set<OperationDefinition.Operation> requested = request.getAllowedOperations();
        if (allowed.containsAll(requested)) {
            return request;
        }
        EnumSet<OperationDefinition.Operation> intersection = EnumSet.copyOf(requested);
        intersection.retainAll(allowed);
        return intersection.isEmpty() ? null : request.mutate().allowedOperations(intersection).build();
    }

    /**
     * @return the result of a request that names a persisted document, which reaches the execution
     * without its document only when persisted documents are not turned on, or {@code null}
     */
    private static @Nullable ExecutionResult persistedDocumentNotSupported(GraphQLRequest request) {
        if (request.getExtensions().get("persistedQuery") != null) {
            // the message and code that clients of automatic persisted queries look for
            return ExecutionResult.newExecutionResult()
                    .addError(GraphqlErrorBuilder.newError()
                            .message("PersistedQueryNotSupported")
                            .errorType(GraphQLErrorType.PERSISTED_DOCUMENT_NOT_SUPPORTED)
                            .extensions(Map.of("code", "PERSISTED_QUERY_NOT_SUPPORTED"))
                            .build())
                    .build();
        }
        if (request.getDocumentId() != null) {
            return GraphQLErrorMapper.notExecuted(GraphQLErrorType.PERSISTED_DOCUMENT_NOT_SUPPORTED,
                    "Persisted documents are not supported");
        }
        return null;
    }

    private CompletionStage<ExecutionResult> executeRequest(GraphQLRequest request) {
        if (request.getDocument().isEmpty()) {
            ExecutionResult unsupported = persistedDocumentNotSupported(request);
            if (unsupported != null) {
                return CompletableFuture.completedFuture(unsupported);
            }
        }
        OperationDataLoaderSupport.OperationRegistry operationRegistry;
        try {
            operationRegistry = dataLoaderSupport.operationRegistry();
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        DataLoaderRegistry beanRegistry = operationRegistry.registry();
        Runnable release = operationRegistry.release();
        CompletionStage<ExecutionResult> stage = executeRequest(request, beanRegistry, release);
        // a subscription releases the registry when its events end
        stage.whenComplete((result, error) -> {
            if (error != null || !isSubscription(result)) {
                release.run();
            }
        });
        return stage;
    }

    private static boolean isSubscription(@Nullable ExecutionResult result) {
        return result != null && result.isDataPresent() && result.getData() instanceof Publisher<?>;
    }

    private CompletionStage<ExecutionResult> executeRequest(GraphQLRequest request, @Nullable DataLoaderRegistry beanRegistry,
                                                            Runnable release) {
        ExecutionInput executionInput;
        try {
            executionInput = executionInput(request, beanRegistry);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        HttpRequest<?> httpRequest = request.getHttpRequest();
        if (executionInputCustomizer.getClass() == DefaultGraphQLExecutionInputCustomizer.class || httpRequest == null) {
            // the built-in customizer returns the input unchanged, and a customizer is given the
            // HTTP request, which a request executed without one, e.g. programmatically, lacks
            return execute(executionInput, request, release);
        }
        @SuppressWarnings("unchecked")
        MutableHttpResponse<String> httpResponse = (MutableHttpResponse<String>) request.getHttpResponse();
        CompletableFuture<ExecutionInput> customized;
        try {
            customized = Mono.from(executionInputCustomizer.customize(executionInput, httpRequest, httpResponse))
                    // a customizer may read the originating request from the Reactor context
                    .contextWrite(context -> context.put(ServerRequestContext.KEY, httpRequest))
                    .toFuture();
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        CompletableFuture<ExecutionResult> result = new CompletableFuture<>();
        AtomicReference<@Nullable ExecutionInput> executing = new AtomicReference<>();
        AtomicReference<@Nullable CompletableFuture<ExecutionResult>> executionFuture = new AtomicReference<>();
        customized.whenComplete((input, error) -> {
            if (error != null) {
                result.completeExceptionally(GraphQLErrorMapper.unwrap(error));
            } else if (input == null) {
                // a customizer that completes empty stops the request, as it did before 6.0
                result.complete(GraphQLErrorMapper.notExecuted(GraphQLErrorType.BAD_REQUEST, "The request was not executed"));
            } else {
                carryOverContext(executionInput.getGraphQLContext(), input.getGraphQLContext());
                // the input is known before GraphQL Java runs, which can run synchronous data
                // fetchers on this thread, so that cancelling the result meanwhile reaches it
                executing.set(input);
                if (result.isCancelled()) {
                    input.cancel();
                    return;
                }
                CompletableFuture<ExecutionResult> inner = execute(input, request, release);
                executionFuture.set(inner);
                if (result.isCancelled()) {
                    inner.cancel(false);
                    input.cancel();
                    return;
                }
                inner.whenComplete((executionResult, e) -> complete(result, executionResult, e));
            }
        });
        // cancelling the result cancels the stage in progress: the customizer, or the execution
        result.whenComplete((r, e) -> {
            if (e instanceof CancellationException) {
                customized.cancel(false);
                CompletableFuture<ExecutionResult> inner = executionFuture.get();
                if (inner != null) {
                    inner.cancel(false);
                }
                ExecutionInput input = executing.get();
                if (input != null) {
                    input.cancel();
                }
            }
        });
        return result;
    }

    /**
     * Copies into the context of a customized input what the request put into the context of the
     * input it was given, such as the graphql-ws connection's session and init payload, which a
     * roles resolver may read. What the customizer put there itself is kept.
     */
    private static void carryOverContext(GraphQLContext original, GraphQLContext customized) {
        if (original == customized) {
            return;
        }
        original.stream().forEach(entry -> {
            if (!customized.hasKey(entry.getKey())) {
                customized.put(entry.getKey(), entry.getValue());
            }
        });
    }

    private static void cancelQuietly(CompletionStage<?> stage) {
        try {
            stage.toCompletableFuture().cancel(false);
        } catch (UnsupportedOperationException e) {
            // a stage that cannot be converted cannot be cancelled either
        }
    }

    private static <T> void complete(CompletableFuture<T> future, @Nullable T value, @Nullable Throwable error) {
        if (error != null) {
            future.completeExceptionally(error);
        } else {
            future.complete(value);
        }
    }

    private ExecutionInput executionInput(GraphQLRequest request, @Nullable DataLoaderRegistry beanRegistry) {
        ExecutionInput.Builder builder = ExecutionInput.newExecutionInput()
                .query(request.getDocument())
                .operationName(request.getOperationName())
                .variables(request.getVariables())
                .extensions(request.getExtensions());
        if (request.getLocale() != null) {
            builder.locale(request.getLocale());
        }
        dataLoaderSupport.configure(builder, request, beanRegistry);
        Map<Object, Object> context = new HashMap<>(4);
        context.put(GraphQLRequest.class, request);
        if (request.getHttpRequest() != null) {
            context.put(HttpRequest.class, request.getHttpRequest());
        }
        builder.graphQLContext(context);
        for (var configurer : request.getExecutionInputConfigurers()) {
            configurer.accept(builder);
        }
        return builder.build();
    }

    /**
     * Puts the request's restrictions into the context of the input that is executed. They are
     * applied last, so that neither a configurer nor a customizer that gives the input a context
     * of its own can lift them.
     */
    private void enforceLimits(ExecutionInput executionInput, GraphQLRequest request, boolean mayIntrospect) {
        if (!mayIntrospect) {
            // GraphQL Java answers __schema and __type with an error
            executionInput.getGraphQLContext().put(Introspection.INTROSPECTION_DISABLED, true);
        }
        if (request.getAllowedOperations().size() < OperationDefinition.Operation.values().length) {
            // enforced on the operation GraphQL Java executes, see OperationTypeInstrumentation
            executionInput.getGraphQLContext().put(OperationTypeInstrumentation.ALLOWED_OPERATIONS_KEY, request.getAllowedOperations());
        }
        if (parserOptions != null) {
            executionInput.getGraphQLContext().put(ParserOptions.class, parserOptions);
        }
    }

    private boolean mayIntrospect(GraphQLRequest request, GraphQLContext context) {
        GraphQLExecutionConfiguration.IntrospectionConfiguration introspection = configuration.getIntrospection();
        if (!introspection.isEnabled()) {
            return false;
        }
        if (introspection.getRoles().isEmpty()) {
            return true;
        }
        if (rolesResolver == null) {
            // no user can be shown to have one of the roles
            return false;
        }
        Collection<String> roles = rolesResolver.roles(request, context);
        return roles != null && roles.stream().anyMatch(introspection.getRoles()::contains);
    }

    private CompletableFuture<ExecutionResult> execute(ExecutionInput executionInput, GraphQLRequest request, Runnable release) {
        CompletableFuture<ExecutionResult> result = new CompletableFuture<>();
        // the deadline starts before execution, so that it counts the time GraphQL Java spends in
        // synchronous data fetchers; without a timeout the sweeper is neither created nor used
        TimeoutSweeper.Entry deadline = deadline(result, executionInput);
        if (result.isDone() || deadline != null && deadline.isTimedOut()) {
            // the executor closed before the operation started, perhaps while an input customizer
            // ran: it is ended, and not started
            release.run();
            return result;
        }
        inFlight.put(executionInput, result);
        if (closed) {
            // the executor closed after the deadline was set, perhaps before it ended the
            // operations in flight: this one is ended, and not started. Both the map and the flag
            // are read and written in the other order by close(), so one of them ends it
            inFlight.remove(executionInput);
            shutDown(result, executionInput);
            release.run();
            return result;
        }
        result.whenComplete((r, e) -> {
            inFlight.remove(executionInput);
            if (deadline != null) {
                if (e instanceof CancellationException) {
                    deadline.complete();
                }
                // the sweeper no longer holds the result
                deadline.done();
            }
            // cancelling the result, for example because the client went away, cancels the execution
            if (e instanceof CancellationException) {
                executionInput.cancel();
            }
        });
        CompletableFuture<ExecutionResult> execution;
        if (deadline != null) {
            // GraphQL Java runs synchronous data fetchers on the thread that starts the execution:
            // it starts on a thread of its own, so that the result, which the sweeper completes
            // when the deadline passes, is returned before they finish
            CompletableFuture<ExecutionResult> started = new CompletableFuture<>();
            Runnable start = PropagatedContext.wrapCurrent(() -> {
                if (result.isDone() || deadline.isTimedOut()) {
                    // timed out or cancelled before it started
                    started.cancel(false);
                    return;
                }
                startExecution(executionInput, request).whenComplete((executionResult, e) -> complete(started, executionResult, e));
            });
            try {
                EXECUTION_STARTER.execute(start);
            } catch (Throwable e) {
                started.completeExceptionally(e);
            }
            execution = started;
        } else {
            execution = startExecution(executionInput, request);
        }
        // the operation stays in flight until its result completes, which is after the errors are
        // mapped and the registry released, so that closing the executor still finds it and ends
        // it if an exception resolver or a destruction hook of the registry blocks
        execution.whenComplete((executionResult, e) -> {
            // the sweeper may own the timeout before its completer completes the result: the
            // errors are then not mapped, which would run the exception resolvers for nothing
            if (result.isDone() || deadline != null && deadline.isTimedOut()) {
                return;
            }
            ExecutionResult mapped = null;
            @Nullable Throwable failure = null;
            try {
                mapped = e != null
                        ? errorMapper.failed(GraphQLErrorMapper.unwrap(e))
                        : errorMapper.mapErrors(executionResult);
                if (mapped.isDataPresent() && mapped.getData() instanceof Publisher<?> events) {
                    Flux<?> cancellable = Flux.from(events)
                            .doOnCancel(executionInput::cancel)
                            .doFinally(signal -> release.run());
                    mapped = mapped.transform(builder -> builder.data(cancellable));
                }
            } catch (Throwable mappingFailure) {
                failure = mappingFailure;
            }
            // the registry is released before the result completes, and before the outcome is
            // claimed, so that the sweeper can still time the operation out while a destruction
            // hook of the registry runs; releasing it again later does nothing
            if (failure != null || !isSubscription(mapped)) {
                release.run();
            }
            // claimed only once the errors are mapped, by exception resolvers that may take a
            // while, so that until then the sweeper can still time the operation out; once the
            // sweeper has claimed it, the sweeper completes the result
            if (deadline != null && !deadline.complete()) {
                return;
            }
            if (failure != null) {
                result.completeExceptionally(failure);
            } else {
                result.complete(mapped);
            }
        });
        return result;
    }

    /**
     * Applies {@code graphql.execution.timeout} to an operation: when it passes, the sweeper
     * completes the result with an error classified {@link GraphQLErrorType#TIMEOUT} and cancels
     * the execution.
     *
     * <p>Once the executor is closed, no sweeper would end the operation, so the result is
     * completed with the error at once and the execution cancelled.</p>
     *
     * @return the operation's entry in the sweeper, or {@code null} without a timeout or once the
     * executor is closed
     */
    private TimeoutSweeper.@Nullable Entry deadline(CompletableFuture<ExecutionResult> result, ExecutionInput executionInput) {
        if (closed) {
            shutDown(result, executionInput);
            return null;
        }
        Duration timeout = configuration.getTimeout();
        if (timeout == null) {
            return null;
        }
        TimeoutSweeper sweeper = timeoutSweeper();
        if (sweeper == null) {
            shutDown(result, executionInput);
            return null;
        }
        return sweeper.register(result, executionInput, timeout);
    }

    /**
     * Ends an operation because the executor closed: completes its result with an error
     * classified {@link GraphQLErrorType#TIMEOUT}, unless it is complete, and cancels it.
     */
    private static void shutDown(CompletableFuture<ExecutionResult> result, ExecutionInput executionInput) {
        endWithShutdownError(result);
        cancel(executionInput);
    }

    private static void endWithShutdownError(CompletableFuture<ExecutionResult> result) {
        try {
            result.complete(GraphQLErrorMapper.notExecuted(GraphQLErrorType.TIMEOUT, TimeoutSweeper.SHUTDOWN_MESSAGE));
        } catch (RuntimeException e) {
            LOG.error("An operation could not be ended as the executor closed", e);
        }
    }

    private static void cancel(ExecutionInput executionInput) {
        try {
            executionInput.cancel();
        } catch (RuntimeException e) {
            LOG.error("An operation could not be cancelled as the executor closed", e);
        }
    }

    /**
     * @return the sweeper that times out operations, created on first use, or {@code null} once
     * the executor is closed
     */
    @Nullable TimeoutSweeper timeoutSweeper() {
        TimeoutSweeper sweeper = timeoutSweeper;
        if (sweeper == null) {
            synchronized (timeoutLock) {
                sweeper = timeoutSweeper;
                if (sweeper == null && !closed) {
                    sweeper = new TimeoutSweeper(TimeoutSweeper.DEFAULT_LINGER, timeoutExecutor);
                    timeoutSweeper = sweeper;
                }
            }
        }
        return sweeper;
    }

    /**
     * Stops the sweeper that times out operations, with the application context. Operations
     * still running, with or without a timeout, are completed with an error classified
     * {@link GraphQLErrorType#TIMEOUT} and cancelled, which releases their data loader
     * registries, even if a data fetcher never completes its stage.
     */
    @Override
    @PreDestroy
    public void close() {
        TimeoutSweeper sweeper;
        synchronized (timeoutLock) {
            closed = true;
            sweeper = timeoutSweeper;
            timeoutSweeper = null;
        }
        if (sweeper != null) {
            sweeper.close();
        }
        // an operation that adds itself after this reads the map sees that the executor is closed
        List<Map.Entry<ExecutionInput, CompletableFuture<ExecutionResult>>> operations = new ArrayList<>(inFlight.entrySet());
        // the results that no thread could be started to complete
        List<CompletableFuture<ExecutionResult>> undispatched = new ArrayList<>();
        try {
            // each result is completed on a thread of its own: completing it runs the callbacks of
            // its caller, which may wait for another operation's result, and so must not hold up the rest
            Executor completer = shutdownCompleter;
            for (Map.Entry<ExecutionInput, CompletableFuture<ExecutionResult>> operation : operations) {
                CompletableFuture<ExecutionResult> result = operation.getValue();
                if (!result.isDone()) {
                    try {
                        completer.execute(() -> endWithShutdownError(result));
                    } catch (RuntimeException | Error e) {
                        // such as a thread that could not be created: the others are still ended
                        LOG.warn("An operation could not be ended on a thread of its own as the executor closed", e);
                        undispatched.add(result);
                    }
                }
            }
            // a result is done as soon as it is completed, before its callbacks run
            long deadline = System.nanoTime() + TimeoutSweeper.DEFAULT_CLOSE_WAIT.toNanos();
            for (Map.Entry<ExecutionInput, CompletableFuture<ExecutionResult>> operation : operations) {
                while (!operation.getValue().isDone() && !undispatched.contains(operation.getValue())
                        && System.nanoTime() < deadline) {
                    LockSupport.parkNanos(CLOSE_POLL_NANOS);
                }
            }
        } finally {
            // cancelled once the results are complete, so that the cancellation is not what ends
            // them; and whatever failed before, so that every operation of the snapshot stops
            for (Map.Entry<ExecutionInput, CompletableFuture<ExecutionResult>> operation : operations) {
                cancel(operation.getKey());
            }
        }
        // last, on this thread, once every other operation is ended and cancelled: their callbacks
        // may wait, but none of the operations is left running
        for (CompletableFuture<ExecutionResult> result : undispatched) {
            endWithShutdownError(result);
        }
    }

    private CompletableFuture<ExecutionResult> startExecution(ExecutionInput executionInput, GraphQLRequest request) {
        try {
            // evaluated after customization so customizers that populate auth context are honored
            boolean mayIntrospect = mayIntrospect(request, executionInput.getGraphQLContext());
            enforceLimits(executionInput, request, mayIntrospect);
            return graphQL().executeAsync(executionInput);
        } catch (Throwable e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private GraphQL graphQL() {
        Boolean isRefreshable = refreshable;
        if (isRefreshable == null) {
            isRefreshable = beanContext.findProxyTargetBeanDefinition(GraphQL.class, null).isPresent();
            refreshable = isRefreshable;
        }
        if (isRefreshable) {
            // a refreshable bean is replaced on refresh, so it is resolved every time
            return beanContext.getProxyTargetBean(GraphQL.class, null);
        }
        GraphQL resolved = graphQL;
        if (resolved != null) {
            return resolved;
        }
        BeanDefinition<GraphQL> definition = beanContext.getBeanDefinition(GraphQL.class);
        resolved = beanContext.getBean(definition);
        if (definition.isSingleton()) {
            // only a singleton is held: a bean of another scope is resolved for each request
            graphQL = resolved;
        }
        return resolved;
    }

    private static <T> List<T> sorted(List<T> beans) {
        List<T> sorted = new ArrayList<>(beans);
        OrderUtil.sort(sorted);
        return List.copyOf(sorted);
    }

    /**
     * The stages that {@link GraphQLInterceptor.Chain#proceed} returned for one request, which
     * cancelling its result cancels.
     */
    private static final class Proceeded {
        private final List<CompletionStage<?>> stages = new ArrayList<>(2);
        private boolean cancelled;

        synchronized boolean isCancelled() {
            return cancelled;
        }

        void add(CompletionStage<?> stage) {
            synchronized (this) {
                if (!cancelled) {
                    stages.add(stage);
                    return;
                }
            }
            // cancelled while the stage was started
            cancelQuietly(stage);
        }

        void cancel() {
            List<CompletionStage<?>> started;
            synchronized (this) {
                cancelled = true;
                started = new ArrayList<>(stages);
                stages.clear();
            }
            for (CompletionStage<?> stage : started) {
                cancelQuietly(stage);
            }
        }
    }
}
