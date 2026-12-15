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
import io.micronaut.context.BeanRegistration;
import io.micronaut.core.order.OrderUtil;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.type.Argument;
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

    /**
     * Starts a task of a request that has a deadline, on a virtual thread of its own, which is
     * interrupted when the deadline passes or the request is cancelled.
     */
    private static final Executor EXECUTION_STARTER = task -> Thread.ofVirtual().name("graphql-execution").start(task);

    private static final Logger LOG = LoggerFactory.getLogger(DefaultGraphQLExecutor.class);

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
     * Starts the tasks of the requests that have a deadline.
     */
    private volatile Executor executionStarter = EXECUTION_STARTER;
    private final Object timeoutLock = new Object();
    private volatile @Nullable GraphQL graphQL;
    private volatile @Nullable Boolean refreshable;
    private volatile @Nullable List<GraphQLRequestObserver> observers;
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
     * @param timeoutExecutor          the executor that completes and cancels requests on timeout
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
        this.errorMapper = new GraphQLErrorMapper(exceptionHandlers(beanContext),
                beanContext.findBean(GraphQLErrorMethods.class).orElse(null), sorted(exceptionResolvers),
                configuration.getErrors(), configuration.getLimits().getMaxErrors());
        this.parserOptions = parserOptions(configuration);
        this.timeoutExecutor = timeoutExecutor != null ? timeoutExecutor : TimeoutSweeper.defaultCompleter();
    }

    /**
     * @param configuration the execution configuration
     * @return the parser options that its limits set, or {@code null} for GraphQL Java's defaults
     */
    static @Nullable ParserOptions parserOptions(GraphQLExecutionConfiguration configuration) {
        ParserOptions options = ExecutionParserOptions.of(configuration);
        return options == ParserOptions.getDefaultOperationParserOptions() ? null : options;
    }

    /**
     * @return the parser options documents are parsed with
     */
    ParserOptions getParserOptions() {
        return parserOptions == null ? ParserOptions.getDefaultOperationParserOptions() : parserOptions;
    }

    @Override
    public CompletionStage<ExecutionResult> execute(GraphQLRequest request) {
        List<GraphQLRequestObserver> requestObservers = observers();
        return requestObservers.isEmpty() ? deadline(request, null) : observe(request, requestObservers);
    }

    /**
     * Executes a request observed by the observers, which are told how it ended whenever its
     * result completes: with a result, an error, a timeout, or because it was cancelled.
     */
    private CompletionStage<ExecutionResult> observe(GraphQLRequest request, List<GraphQLRequestObserver> requestObservers) {
        List<GraphQLRequestObserver.Observation> observations = new ArrayList<>(requestObservers.size());
        Map<Object, Object> context = new HashMap<>(4);
        for (GraphQLRequestObserver observer : requestObservers) {
            GraphQLRequestObserver.Observation observation = observer.observe(request);
            observations.add(observation);
            context.put(observation.getClass(), observation);
        }
        CompletionStage<ExecutionResult> stage;
        try {
            // the observations are put into the context of the input that is executed, whatever
            // request an interceptor passes on, such as one it builds itself
            stage = deadline(request, context);
        } catch (RuntimeException e) {
            stage = CompletableFuture.failedFuture(e);
        }
        // the stage itself is returned, so that cancelling it completes the observations too
        stage.whenComplete((result, error) -> {
            GraphQLRequestOutcome outcome = GraphQLRequestOutcome.of(result, error);
            for (GraphQLRequestObserver.Observation observation : observations) {
                try {
                    observation.complete(outcome, result, error);
                } catch (RuntimeException e) {
                    LOG.warn("Observer of a GraphQL request failed", e);
                }
            }
        });
        return stage;
    }

    private List<GraphQLRequestObserver> observers() {
        List<GraphQLRequestObserver> resolved = observers;
        if (resolved == null) {
            Collection<GraphQLRequestObserver> beans = beanContext.getBeansOfType(GraphQLRequestObserver.class);
            resolved = beans == null ? List.of() : sorted(new ArrayList<>(beans));
            observers = resolved;
        }
        return resolved;
    }

    /**
     * Executes a request within its deadline, if a timeout is configured. Without one, the
     * request pays nothing for the sweeper: it is neither registered nor tracked.
     */
    private CompletionStage<ExecutionResult> deadline(GraphQLRequest request, @Nullable Map<Object, Object> observed) {
        Duration timeout = configuration.getTimeout();
        return timeout == null ? chain(request, null, observed) : execute(request, timeout, observed);
    }

    /**
     * Executes a request that has a deadline, which counts from now: the interceptors, the
     * customizer and the execution all run within it. The sweeper completes the result with an
     * error classified {@link GraphQLErrorType#TIMEOUT} when the deadline passes. The request
     * starts on a thread of its own, so that the result is returned before an interceptor or a
     * data fetcher that blocks returns.
     */
    private CompletionStage<ExecutionResult> execute(GraphQLRequest request, Duration timeout, @Nullable Map<Object, Object> observed) {
        CompletableFuture<ExecutionResult> result = new CompletableFuture<>();
        TimeoutSweeper sweeper = timeoutSweeper();
        if (sweeper == null) {
            // the executor is closed, and no sweeper would end the request: it is not started
            endWithShutdownError(result);
            return result;
        }
        OwnThreads threads = new OwnThreads(executionStarter);
        // the request's threads are stopped and interrupted as soon as it times out, apart from
        // completing the result: a resolver blocked on a worker of the executor that completes
        // it, which it may hold the last of, is interrupted first, rather than waited for
        TimeoutSweeper.Entry deadline = sweeper.register(result, null, timeout, () -> {
            threads.stop();
            threads.interrupt();
        });
        threads.deadline = deadline;
        AtomicReference<@Nullable CompletionStage<ExecutionResult>> chained = new AtomicReference<>();
        // timing out, or cancelling the result, for example because the client went away, cancels
        // the interceptor, the customizer or the execution in progress, and then interrupts the
        // request's threads, e.g. a data fetcher blocked on I/O: GraphQL Java starts no further
        // data fetcher of a cancelled execution
        result.whenComplete((r, e) -> {
            boolean cancelled = e instanceof CancellationException;
            if (cancelled) {
                // claimed, so that the sweeper leaves the request alone
                deadline.complete();
            }
            // the sweeper no longer holds the result
            deadline.done();
            if (cancelled || deadline.isEnded()) {
                threads.stop();
                CompletionStage<ExecutionResult> stage = chained.get();
                if (stage != null) {
                    cancelQuietly(stage);
                }
                threads.interrupt();
            }
        });
        if (result.isDone() || deadline.isEnded()) {
            // ended as it registered, because the executor closed meanwhile: the sweeper claimed
            // it, though its completer may not have completed the result yet
            return result;
        }
        try {
            threads.start(() -> {
                if (result.isDone() || deadline.isEnded()) {
                    // claimed, or cancelled, before its thread started
                    return;
                }
                CompletionStage<ExecutionResult> stage;
                try {
                    stage = chain(request, threads, observed);
                } catch (Throwable e) {
                    if (deadline.complete()) {
                        result.completeExceptionally(e);
                    }
                    return;
                }
                chained.set(stage);
                if (result.isDone() || deadline.isEnded()) {
                    // timed out or cancelled while the chain started
                    cancelQuietly(stage);
                } else {
                    // the outcome is claimed before the result completes: once the sweeper has
                    // claimed it, the sweeper completes the result, and the chain's is dropped
                    stage.whenComplete((executionResult, e) -> {
                        if (deadline.complete()) {
                            complete(result, executionResult, e);
                        }
                    });
                }
            });
        } catch (Throwable e) {
            if (deadline.complete()) {
                result.completeExceptionally(e);
            }
        }
        return result;
    }

    private CompletionStage<ExecutionResult> chain(GraphQLRequest request, @Nullable OwnThreads threads,
                                                   @Nullable Map<Object, Object> observed) {
        if (interceptors.isEmpty()) {
            return proceed(0, request, request.getAllowedOperations(), null, threads, observed);
        }
        // an interceptor may return a stage that depends on the one that Chain.proceed returned,
        // e.g. with thenApply, which cancelling does not cancel: cancelling the result cancels
        // every stage that Chain.proceed returned as well, and stops one it has not yet returned
        Proceeded proceeded = new Proceeded();
        CompletionStage<ExecutionResult> stage = proceed(0, request, request.getAllowedOperations(), proceeded, threads, observed);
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
                                                     @Nullable Proceeded proceeded, @Nullable OwnThreads threads,
                                                     @Nullable Map<Object, Object> observed) {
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
            return executeRequest(restricted, threads, observed);
        }
        Set<OperationDefinition.Operation> restrictedOperations = restricted.getAllowedOperations();
        try {
            return interceptors.get(index).intercept(restricted, next -> {
                if (proceeded == null) {
                    return proceed(index + 1, next, restrictedOperations, null, threads, observed);
                }
                if (proceeded.isCancelled()) {
                    // the result was cancelled before the interceptor proceeded
                    return CompletableFuture.failedFuture(new CancellationException("The operation was cancelled"));
                }
                CompletionStage<ExecutionResult> stage = proceed(index + 1, next, restrictedOperations, proceeded, threads, observed);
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

    private CompletionStage<ExecutionResult> executeRequest(GraphQLRequest request, @Nullable OwnThreads threads,
                                                            @Nullable Map<Object, Object> observed) {
        // the context of the request, such as the current HTTP request and the security context,
        // as it is when the operation starts: data fetchers can run on any thread later
        PropagatedContext propagatedContext = PropagatedContext.find().orElse(null);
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
        CompletionStage<ExecutionResult> stage = executeRequest(request, beanRegistry, release, threads, propagatedContext, observed);
        // the registry is released before the result completes, so that whoever waits for the
        // result sees it closed; a subscription releases it when its events end
        CompletableFuture<ExecutionResult> execution = stage.toCompletableFuture();
        CompletableFuture<ExecutionResult> released = execution.whenComplete((result, error) -> {
            if (error != null || !isSubscription(result)) {
                release.run();
            }
        });
        // cancelling the result cancels the execution, and releases the registry: the action of a
        // stage that is already complete, as a cancelled one is, does not run
        released.whenComplete((result, error) -> {
            if (released.isCancelled()) {
                execution.cancel(false);
                release.run();
            }
        });
        return released;
    }

    private static boolean isSubscription(@Nullable ExecutionResult result) {
        return result != null && result.isDataPresent() && result.getData() instanceof Publisher<?>;
    }

    private CompletionStage<ExecutionResult> executeRequest(GraphQLRequest request, @Nullable DataLoaderRegistry beanRegistry,
                                                            Runnable release, @Nullable OwnThreads threads,
                                                            @Nullable PropagatedContext propagatedContext,
                                                            @Nullable Map<Object, Object> observed) {
        ExecutionInput executionInput;
        try {
            executionInput = executionInput(request, beanRegistry);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        if (observed != null) {
            executionInput.getGraphQLContext().putAll(observed);
        }
        HttpRequest<?> httpRequest = request.getHttpRequest();
        if (executionInputCustomizer.getClass() == DefaultGraphQLExecutionInputCustomizer.class || httpRequest == null) {
            // the built-in customizer returns the input unchanged, and a customizer is given the
            // HTTP request, which a request executed without one, e.g. programmatically, lacks
            return execute(executionInput, request, release, threads, propagatedContext);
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
                CompletableFuture<ExecutionResult> inner = execute(input, request, release, threads, propagatedContext);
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
                // the input the customizer was given, which a customizer still running may check
                executionInput.cancel();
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

    private CompletableFuture<ExecutionResult> execute(ExecutionInput executionInput, GraphQLRequest request,
                                                       Runnable release, @Nullable OwnThreads threads,
                                                       @Nullable PropagatedContext propagatedContext) {
        CompletableFuture<ExecutionResult> result = new CompletableFuture<>();
        // the pending values of the data fetchers, which cancelling the execution cancels: GraphQL
        // Java's own cancellation only stops it from starting further data fetchers
        InFlightFetches fetches = new InFlightFetches();
        executionInput.getGraphQLContext().put(InFlightFetches.KEY, fetches);
        Runnable cancel = () -> {
            executionInput.cancel();
            fetches.cancel();
        };
        // cancelling the result, for example because the client went away or the deadline passed,
        // cancels the execution
        result.whenComplete((r, e) -> {
            if (e instanceof CancellationException) {
                cancel.run();
            }
        });
        if (threads != null) {
            // the deadline may pass while a synchronous data fetcher runs, before the result is
            // returned: the execution is cancelled at once, and is not started if it already passed
            threads.onStop(cancel);
        }
        CompletableFuture<ExecutionResult> execution;
        Integer maxDocumentLength = configuration.getLimits().getMaxDocumentLength();
        if (executionInput.isCancelled()) {
            // the deadline passed, or the result was cancelled, while an interceptor or a customizer ran
            result.cancel(false);
            return result;
        } else if (maxDocumentLength != null && executionInput.getQuery().length() > maxDocumentLength) {
            // checked before the document is parsed
            result.complete(GraphQLErrorMapper.notExecuted(GraphQLErrorType.BAD_REQUEST,
                    "The document is longer than the maximum of " + maxDocumentLength + " characters"));
            return result;
        } else if (threads != null && !threads.isCurrent()) {
            // a request that has a deadline, which an asynchronous interceptor or customizer passed
            // on from a thread of its own: GraphQL Java runs synchronous data fetchers on the thread
            // that starts the execution, so it starts on one of the request's own threads
            CompletableFuture<ExecutionResult> started = new CompletableFuture<>();
            try {
                threads.start(() -> {
                    if (result.isDone()) {
                        // cancelled before it started
                        started.cancel(false);
                        return;
                    }
                    startExecution(executionInput, request, propagatedContext).whenComplete((executionResult, e) -> complete(started, executionResult, e));
                });
            } catch (Throwable e) {
                started.completeExceptionally(e);
            }
            execution = started;
        } else {
            execution = startExecution(executionInput, request, propagatedContext);
        }
        execution.whenComplete((executionResult, e) -> {
            // once the sweeper owns the timeout the errors are not mapped, which would run the
            // exception resolvers for nothing
            if (result.isDone() || threads != null && threads.isEnded()) {
                return;
            }
            try {
                ExecutionResult mapped = e != null
                        ? errorMapper.failed(GraphQLErrorMapper.unwrap(e))
                        : errorMapper.mapErrors(executionResult, executionInput.getGraphQLContext().get(FetchEnvironments.KEY));
                if (mapped.isDataPresent() && mapped.getData() instanceof Publisher<?> events) {
                    // cancelling a pending fetch completes it, and GraphQL Java may then give
                    // an event as the subscription is cancelled, which is not delivered
                    Flux<?> cancellable = Flux.from(events)
                            .doOnCancel(cancel)
                            .filter(event -> !fetches.isCancelled())
                            .doFinally(signal -> release.run());
                    mapped = mapped.transform(builder -> builder.data(cancellable));
                }
                result.complete(mapped);
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        });
        return result;
    }

    private static void endWithShutdownError(CompletableFuture<ExecutionResult> result) {
        try {
            result.complete(GraphQLErrorMapper.notExecuted(GraphQLErrorType.UNAVAILABLE, TimeoutSweeper.SHUTDOWN_MESSAGE));
        } catch (RuntimeException e) {
            LOG.error("An operation could not be ended as the executor closed", e);
        }
    }

    /**
     * @return the sweeper that times out requests, created on first use, or {@code null} once
     * the executor is closed
     */
    /**
     * Sets what starts the tasks of the requests that have a deadline, so that a test controls
     * when they start, and replaces the sweeper.
     *
     * @param starter what starts each task, on a new thread
     * @param sweeper the sweeper
     */
    void startWith(Executor starter, TimeoutSweeper sweeper) {
        executionStarter = starter;
        synchronized (timeoutLock) {
            timeoutSweeper = sweeper;
        }
    }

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
     * Stops the sweeper that times out requests, with the application context. The requests that
     * have a timeout and are still running are completed with an error classified
     * {@link GraphQLErrorType#UNAVAILABLE}, not as timeouts, and cancelled, which
     * releases their data loader registries, even if a data fetcher never completes its stage. A
     * request without a timeout is not tracked, so that it pays nothing for the sweeper, and is
     * left to complete.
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
    }

    private CompletableFuture<ExecutionResult> startExecution(ExecutionInput executionInput, GraphQLRequest request,
                                                              @Nullable PropagatedContext propagatedContext) {
        try {
            // evaluated after customization so customizers that populate auth context are honored
            boolean mayIntrospect = mayIntrospect(request, executionInput.getGraphQLContext());
            enforceLimits(executionInput, request, mayIntrospect);
            // put last, like the limits, so that a customizer that gives the input a context of its
            // own keeps it; the resolver methods of @GraphQLApi beans run within it, and not in the
            // context of whatever else the thread that calls them runs
            // a request with no context of its own, such as one executed programmatically, runs in
            // the one that its input was given, if any
            PropagatedContext started = propagatedContext != null
                    ? propagatedContext
                    : executionInput.getGraphQLContext().<PropagatedContext>get(PropagatedContext.class);
            executionInput.getGraphQLContext().put(PropagatedContext.class, OperationPropagatedContext.start(started));
            if (errorMapper.needsEnvironments()) {
                // for the @GraphQLError methods that take the environment of the field that failed
                executionInput.getGraphQLContext().put(FetchEnvironments.KEY, new FetchEnvironments());
            }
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

    /**
     * @return the {@link GraphQLExceptionHandler} beans, each with the exception type that its
     * bean definition resolved at compile time
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static List<GraphQLErrorMapper.Handler> exceptionHandlers(BeanContext beanContext) {
        List<GraphQLErrorMapper.Handler> handlers = new ArrayList<>();
        for (BeanRegistration<GraphQLExceptionHandler> registration : beanContext.getBeanRegistrations(GraphQLExceptionHandler.class)) {
            List<Argument<?>> typeArguments = registration.getBeanDefinition().getTypeArguments(GraphQLExceptionHandler.class);
            Class<?> type = typeArguments.isEmpty() ? Throwable.class : typeArguments.get(0).getType();
            handlers.add(new GraphQLErrorMapper.ExceptionHandler(type, registration.getBean()));
        }
        return List.copyOf(handlers);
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

    /**
     * The threads that a request that has a deadline runs on, which are its own.
     */
    private static final class OwnThreads {
        private final Executor starter;
        private final Set<Thread> running = ConcurrentHashMap.newKeySet();
        private final List<Runnable> onStop = new ArrayList<>(1);
        /**
         * The request's entry in the sweeper, through which the sweeper claims it to end it.
         */
        private volatile TimeoutSweeper.@Nullable Entry deadline;
        private volatile boolean stopped;

        /**
         * @param starter what starts the request's tasks, each on a new thread
         */
        OwnThreads(Executor starter) {
            this.starter = starter;
        }

        /**
         * Runs a task on a new thread, unless the request was stopped.
         *
         * @param task the task
         */
        void start(Runnable task) {
            starter.execute(PropagatedContext.wrapCurrent(() -> {
                Thread thread = Thread.currentThread();
                running.add(thread);
                try {
                    if (!stopped) {
                        task.run();
                    }
                } finally {
                    running.remove(thread);
                    // an interrupt that arrives as the task ends is not left to the end of the thread
                    Thread.interrupted();
                }
            }));
        }

        /**
         * @return whether the request was stopped, or the sweeper claimed it to end it
         */
        boolean isEnded() {
            TimeoutSweeper.Entry entry = deadline;
            return stopped || entry != null && entry.isEnded();
        }

        /**
         * @return whether the current thread is one of the request's own
         */
        boolean isCurrent() {
            return running.contains(Thread.currentThread());
        }

        /**
         * Runs an action when the request is stopped, or now if it already was.
         *
         * @param action the action
         */
        void onStop(Runnable action) {
            synchronized (this) {
                if (!stopped) {
                    onStop.add(action);
                    return;
                }
            }
            action.run();
        }

        /**
         * Stops the request: a task is no longer started, and the actions to run when it stops run.
         */
        void stop() {
            List<Runnable> actions;
            synchronized (this) {
                stopped = true;
                actions = new ArrayList<>(onStop);
                onStop.clear();
            }
            for (Runnable action : actions) {
                action.run();
            }
        }

        /**
         * Interrupts the threads that run a task of the request. They are the request's own, and
         * run nothing else.
         */
        void interrupt() {
            for (Thread thread : running) {
                thread.interrupt();
            }
        }
    }
}
