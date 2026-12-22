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
import graphql.ExperimentalApi;
import graphql.GraphQL;
import graphql.GraphQLError;
import graphql.GraphQLContext;
import graphql.GraphqlErrorBuilder;
import graphql.incremental.DeferPayload;
import graphql.incremental.DelayedIncrementalPartialResult;
import graphql.incremental.DelayedIncrementalPartialResultImpl;
import graphql.incremental.IncrementalExecutionResult;
import graphql.incremental.IncrementalExecutionResultImpl;
import graphql.incremental.IncrementalPayload;
import graphql.introspection.Introspection;
import graphql.language.OperationDefinition;
import graphql.parser.ParserOptions;
import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanProvider;
import io.micronaut.context.BeanRegistration;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.async.propagation.ReactorPropagation;
import io.micronaut.core.order.OrderUtil;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.security.GraphQLRolesResolver;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.context.ServerRequestContext;
import io.micronaut.inject.BeanDefinition;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.dataloader.DataLoaderRegistry;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;
import reactor.core.publisher.Sinks;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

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
    private static final String NOT_ENDED = "An operation could not be ended as the executor closed";

    private final BeanContext beanContext;
    private final List<GraphQLInterceptor> interceptors;
    private final GraphQLExecutionInputCustomizer executionInputCustomizer;
    private final OperationDataLoaderSupport dataLoaderSupport;
    private final GraphQLExecutionConfiguration configuration;
    private final @Nullable GraphQLRolesResolver rolesResolver;
    private final GraphQLErrorMapper errorMapper;
    private final @Nullable ParserOptions parserOptions;
    /**
     * What ends each execution that is delivering events or incremental payloads, or is about to,
     * when the executor closes.
     */
    private final Map<ExecutionInput, Runnable> inFlight = new ConcurrentHashMap<>();
    private final Executor timeoutExecutor;
    /**
     * Starts the tasks of the requests that have a deadline.
     */
    private volatile Executor executionStarter = EXECUTION_STARTER;
    private final Object timeoutLock = new Object();
    private final AtomicReference<@Nullable GraphQL> graphQL = new AtomicReference<>();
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
                configuration, null);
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
    @Inject
    public DefaultGraphQLExecutor(BeanContext beanContext,
                                  List<GraphQLInterceptor> interceptors,
                                  List<GraphQLExceptionResolver> exceptionResolvers,
                                  GraphQLExecutionInputCustomizer executionInputCustomizer,
                                  @Nullable BeanProvider<DataLoaderRegistry> dataLoaderRegistry,
                                  List<DataLoaderRegistrar> dataLoaderRegistrars,
                                  GraphQLExecutionConfiguration configuration,
                                  @Nullable GraphQLRolesResolver rolesResolver) {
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
        // a virtual thread for each timeout, apart from any pool that a resolver can hold
        this.timeoutExecutor = TimeoutSweeper.defaultCompleter();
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
     * result completes: with a result, an error, a timeout, or because it was cancelled. An
     * observer that fails does not fail the request, which it then does not observe.
     */
    private CompletionStage<ExecutionResult> observe(GraphQLRequest request, List<GraphQLRequestObserver> requestObservers) {
        List<GraphQLRequestObserver.Observation> observations = new ArrayList<>(requestObservers.size());
        Map<Object, Object> context = new HashMap<>(4);
        for (GraphQLRequestObserver observer : requestObservers) {
            GraphQLRequestObserver.Observation observation;
            try {
                observation = observer.observe(request);
            } catch (Throwable e) {
                // as when it fails to complete: the request executes, and the observations that
                // the other observers started are completed
                LOG.warn("Observer of a GraphQL request failed", e);
                continue;
            }
            observations.add(observation);
            context.put(observation.getClass(), observation);
        }
        // completed in the context of the request, on whatever thread ends it, such as that of the timeout
        Observations observing = new Observations(observations, PropagatedContext.getOrEmpty());
        if (incremental(request)) {
            // payloads that end without the caller, at the deadline or as the executor closes,
            // complete the observations
            context.put(Observations.class, observing);
        }
        CompletionStage<ExecutionResult> stage;
        try {
            // the observations are put into the context of the input that is executed, whatever
            // request an interceptor passes on, such as one it builds itself
            stage = deadline(request, context);
        } catch (Throwable e) {
            stage = CompletableFuture.failedFuture(e);
        }
        if (!incremental(request)) {
            // the stage itself is returned, so that cancelling it completes the observations too
            stage.whenComplete((result, error) -> observing.complete(GraphQLRequestOutcome.of(result, error), result, error));
            return stage;
        }
        // the observations of an operation that defers fragments complete once its last
        // incremental payload is delivered, or they are cancelled or fail
        CompletionStage<ExecutionResult> source = stage;
        CompletableFuture<ExecutionResult> result = new CompletableFuture<>();
        source.whenComplete((executionResult, error) -> {
            if (error == null && executionResult instanceof IncrementalExecutionResult incremental
                    && incremental.getIncrementalItemPublisher() != null) {
                deliver(result, observing.untilLastPayload(incremental), null);
            } else {
                observing.complete(GraphQLRequestOutcome.of(executionResult, error), executionResult, error);
                deliver(result, executionResult, error);
            }
        });
        result.whenComplete((r, e) -> {
            if (e instanceof CancellationException) {
                cancelQuietly(source);
                observing.complete(GraphQLRequestOutcome.CANCELLED, null, e);
            }
        });
        return result;
    }

    /**
     * @return whether the request may receive incremental results, which the configuration allows
     */
    private boolean incremental(GraphQLRequest request) {
        return request.isIncrementalDelivery() && configuration.getIncremental().isEnabled();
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
        OwnThreads threads = new OwnThreads(executionStarter, timeout, TimeoutSweeper.deadlineNanos(timeout));
        // the request's threads are stopped and interrupted as soon as it times out, apart from
        // completing the result: a resolver blocked on a worker of the executor that completes
        // it, which it may hold the last of, is interrupted first, rather than waited for
        TimeoutSweeper.Entry deadline = sweeper.register(result, null, timeout, threads.deadlineNanos(), () -> {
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
                    stage.whenComplete((executionResult, e) -> {
                        if (e == null) {
                            ExecutionResults.discard(executionResult);
                        }
                    });
                } else {
                    // the outcome is claimed before the result completes: once the sweeper has
                    // claimed it, the sweeper completes the result, and the chain's is dropped
                    stage.whenComplete((executionResult, e) -> {
                        if (deadline.complete()) {
                            deliver(result, executionResult, e);
                        } else if (e == null) {
                            ExecutionResults.discard(executionResult);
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
        if (interceptors.isEmpty() && !incremental(request)) {
            // nothing to track: no interceptor proceeds, and the result, that of the only
            // execution, has no incremental payloads
            return proceed(0, request, request.getAllowedOperations(), null, null, threads, observed);
        }
        // an interceptor may return a stage that depends on the one that Chain.proceed returned,
        // e.g. with thenApply, which cancelling does not cancel: cancelling the result cancels
        // every stage that Chain.proceed returned as well, and stops one it has not yet returned
        Proceeded proceeded = interceptors.isEmpty() ? null : new Proceeded();
        PendingPayloads pending = new PendingPayloads();
        PropagatedContext propagatedContext = PropagatedContext.getOrEmpty();
        CompletionStage<ExecutionResult> stage = proceed(0, request, request.getAllowedOperations(), proceeded, pending, threads, observed);
        // the incremental payloads that the result does not deliver, which an interceptor dropped,
        // are discarded: their execution is cancelled and their registry released
        CompletableFuture<ExecutionResult> delivered = new CompletableFuture<>();
        stage.whenComplete((result, error) -> {
            if (error != null || delivered.isDone()) {
                // failed, or cancelled by the caller: nothing is delivered
                pending.discardUnlessDelivered(null);
                if (error != null) {
                    delivered.completeExceptionally(error);
                } else {
                    ExecutionResults.discard(result);
                }
                return;
            }
            try {
                // an interceptor may answer with errors of its own, which no execution mapped
                deliver(delivered, pending.deliver(result == null ? null : errorMapper.withCodeExtension(result)), null);
            } catch (RuntimeException | Error e) {
                pending.discardUnlessDelivered(null);
                delivered.completeExceptionally(e);
            }
        });
        // cancelling the result cancels the request, and discards the payloads of its executions
        delivered.whenComplete((result, error) -> {
            if (error instanceof CancellationException) {
                propagatedContext.propagate(() -> {
                    cancelQuietly(stage);
                    if (proceeded != null) {
                        proceeded.cancel();
                    }
                    pending.discardUnlessDelivered(null);
                });
            }
        });
        return delivered;
    }

    /**
     * Passes a request to the next interceptor, or executes it after the last. The operation
     * types a request may execute can only narrow along the chain: an interceptor that passes on
     * a request of its own, built without {@link GraphQLRequest#mutate()}, keeps the restriction
     * of the request it received, such as the query-only restriction of a GET request. The rest of
     * the chain runs in the context that the interceptor was called in, on whatever thread it
     * proceeds, see {@link InterceptorContext}.
     */
    private CompletionStage<ExecutionResult> proceed(int index, GraphQLRequest request, Set<OperationDefinition.Operation> allowed,
                                                     @Nullable Proceeded proceeded, @Nullable PendingPayloads pending,
                                                     @Nullable OwnThreads threads, @Nullable Map<Object, Object> observed) {
        GraphQLRequest restricted;
        try {
            restricted = restrict(request, allowed);
        } catch (Throwable e) {
            return CompletableFuture.failedFuture(e);
        }
        if (restricted == null) {
            return CompletableFuture.completedFuture(errorMapper.notExecutedResult(GraphQLErrorType.OPERATION_NOT_ALLOWED,
                    "This request cannot execute any operation"));
        }
        if (index == interceptors.size()) {
            return executeRequest(restricted, pending, threads, observed);
        }
        Set<OperationDefinition.Operation> restrictedOperations = restricted.getAllowedOperations();
        InterceptorContext context = new InterceptorContext();
        try {
            return interceptors.get(index).intercept(restricted, next -> {
                if (proceeded == null) {
                    return context.proceed(() -> proceed(index + 1, next, restrictedOperations, null, pending, threads, observed));
                }
                if (proceeded.isCancelled()) {
                    // the result was cancelled before the interceptor proceeded
                    return CompletableFuture.failedFuture(new CancellationException("The operation was cancelled"));
                }
                CompletionStage<ExecutionResult> stage = context.proceed(
                        () -> proceed(index + 1, next, restrictedOperations, proceeded, pending, threads, observed));
                proceeded.add(stage);
                return stage;
            });
        } catch (Throwable e) {
            return CompletableFuture.failedFuture(e);
        } finally {
            context.returned = true;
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
    private @Nullable ExecutionResult persistedDocumentNotSupported(GraphQLRequest request) {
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
            return errorMapper.notExecutedResult(GraphQLErrorType.PERSISTED_DOCUMENT_NOT_SUPPORTED,
                    "Persisted documents are not supported");
        }
        return null;
    }

    private CompletionStage<ExecutionResult> executeRequest(GraphQLRequest request, @Nullable PendingPayloads pending,
                                                            @Nullable OwnThreads threads,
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
        } catch (Throwable e) {
            return CompletableFuture.failedFuture(e);
        }
        DataLoaderRegistry beanRegistry = operationRegistry.registry();
        Runnable release = operationRegistry.release();
        CompletionStage<ExecutionResult> stage = executeRequest(request, beanRegistry, release, pending, threads, propagatedContext, observed);
        // the registry is released before the result completes, so that whoever waits for the
        // result sees it closed; a subscription releases it when its events end, and an operation
        // that defers fragments when its incremental payloads end
        CompletableFuture<ExecutionResult> execution = stage.toCompletableFuture();
        CompletableFuture<ExecutionResult> released = execution.whenComplete((result, error) -> {
            if (error != null || !isSubscription(result) && !(result instanceof IncrementalExecutionResult)) {
                release.run();
            }
        });
        // cancelling the result cancels the execution, discards its result if it completed the
        // moment the result was cancelled, and releases the registry: the action above is
        // skipped once the result it would complete is cancelled
        released.whenComplete((result, error) -> {
            if (released.isCancelled()) {
                execution.cancel(false);
                execution.whenComplete((executionResult, e) -> {
                    if (e == null) {
                        ExecutionResults.discard(executionResult);
                    }
                    release.run();
                });
            }
        });
        return released;
    }

    private static boolean isSubscription(@Nullable ExecutionResult result) {
        return result != null && result.isDataPresent() && result.getData() instanceof Publisher<?>;
    }

    private CompletionStage<ExecutionResult> executeRequest(GraphQLRequest request, @Nullable DataLoaderRegistry beanRegistry,
                                                            Runnable release, @Nullable PendingPayloads pending,
                                                            @Nullable OwnThreads threads, @Nullable PropagatedContext propagatedContext,
                                                            @Nullable Map<Object, Object> observed) {
        ExecutionInput executionInput;
        try {
            executionInput = executionInput(request, beanRegistry);
        } catch (Throwable e) {
            return CompletableFuture.failedFuture(e);
        }
        if (observed != null) {
            executionInput.getGraphQLContext().putAll(observed);
        }
        HttpRequest<?> httpRequest = request.getHttpRequest();
        if (executionInputCustomizer.getClass() == DefaultGraphQLExecutionInputCustomizer.class || httpRequest == null) {
            // the built-in customizer returns the input unchanged, and a customizer is given the
            // HTTP request, which a request executed without one, e.g. programmatically, lacks
            return execute(executionInput, request, release, pending, threads, propagatedContext);
        }
        CompletableFuture<ExecutionInput> customized = customize(executionInput, request, httpRequest, propagatedContext);
        CompletableFuture<ExecutionResult> result = new CompletableFuture<>();
        CustomizedExecution execution = new CustomizedExecution(result);
        customized.whenComplete((input, error) -> {
            if (error != null) {
                result.completeExceptionally(StreamErrors.unwrap(error));
            } else if (input == null) {
                // a customizer that completes empty stops the request, as it did before 6.0
                result.complete(errorMapper.notExecutedResult(GraphQLErrorType.BAD_REQUEST, "The request was not executed"));
            } else {
                continueIn(propagatedContext, result, () -> {
                    carryOverContext(executionInput.getGraphQLContext(), input.getGraphQLContext());
                    execution.start(input, () -> execute(input, request, release, pending, threads, propagatedContext));
                });
            }
        });
        // cancelling the result cancels the stage in progress: the customizer, or the execution
        result.whenComplete((r, e) -> {
            if (e instanceof CancellationException) {
                runIn(propagatedContext, () -> {
                    customized.cancel(false);
                    // the input the customizer was given, which a customizer still running may check
                    executionInput.cancel();
                    execution.cancel();
                });
            }
        });
        return result;
    }

    private CompletableFuture<ExecutionInput> customize(ExecutionInput executionInput, GraphQLRequest request, HttpRequest<?> httpRequest,
                                                        @Nullable PropagatedContext propagatedContext) {
        @SuppressWarnings("unchecked")
        MutableHttpResponse<String> httpResponse = (MutableHttpResponse<String>) request.getHttpResponse();
        try {
            return Mono.from(executionInputCustomizer.customize(executionInput, httpRequest, httpResponse))
                    // a customizer may read the originating request from the Reactor context
                    .contextWrite(context -> (propagatedContext == null
                            ? context
                            : ReactorPropagation.addPropagatedContext(context, propagatedContext))
                            .put(ServerRequestContext.KEY, httpRequest))
                    .toFuture();
        } catch (Throwable e) {
            return CompletableFuture.failedFuture(e);
        }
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

    /**
     * Cancels an execution: GraphQL Java starts no further data fetcher, and the pending values
     * of those that it started, which its {@link InFlightFetches} hold, are cancelled. What their
     * cancellation runs is the application's, and runs in the context of the operation, on whatever
     * thread ends it, such as that of the timeout.
     */
    private static void cancel(ExecutionInput executionInput) {
        executionInput.cancel();
        InFlightFetches fetches = executionInput.getGraphQLContext().get(InFlightFetches.KEY);
        if (fetches != null) {
            OperationPropagatedContext.of(executionInput.getGraphQLContext()).propagate(fetches::cancel);
        }
    }

    /**
     * @return whether the execution was cancelled, after which no event of a subscription is
     * delivered
     */
    private static boolean isCancelled(ExecutionInput executionInput) {
        InFlightFetches fetches = executionInput.getGraphQLContext().get(InFlightFetches.KEY);
        return fetches != null && fetches.isCancelled();
    }

    private static void cancelQuietly(CompletionStage<?> stage) {
        try {
            if (stage instanceof Future<?> future) {
                future.cancel(false);
            } else {
                stage.toCompletableFuture().cancel(false);
            }
        } catch (UnsupportedOperationException e) {
            // a stage that cannot be cancelled
        }
    }

    /**
     * Completes the result of a request, or, if it was completed already, for example cancelled
     * the moment the execution finished, discards what no one will receive.
     */
    private static void deliver(CompletableFuture<ExecutionResult> future, @Nullable ExecutionResult value, @Nullable Throwable error) {
        if (error != null) {
            future.completeExceptionally(error);
        } else if (!future.complete(value)) {
            ExecutionResults.discard(value);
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
        request.applyExecutionInputConfigurers(builder);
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
        if (configuration.getIncremental().isEnabled()) {
            if (request.isIncrementalDelivery()) {
                executionInput.getGraphQLContext().put(ExperimentalApi.ENABLE_INCREMENTAL_SUPPORT, true);
            } else {
                // GraphQL Java would run deferred fragments with the rest, see OperationTypeInstrumentation
                executionInput.getGraphQLContext().put(ExperimentalApi.ENABLE_INCREMENTAL_SUPPORT, false);
                executionInput.getGraphQLContext().put(OperationTypeInstrumentation.INCREMENTAL_NOT_ACCEPTED_KEY, true);
            }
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
                                                       Runnable release, @Nullable PendingPayloads pending,
                                                       @Nullable OwnThreads threads, @Nullable PropagatedContext propagatedContext) {
        CompletableFuture<ExecutionResult> result = new CompletableFuture<>();
        // the pending values of the data fetchers, which cancelling the execution cancels: GraphQL
        // Java's own cancellation only stops it from starting further data fetchers
        executionInput.getGraphQLContext().put(InFlightFetches.KEY, new InFlightFetches());
        // cancelling the result, for example because the client went away or the deadline passed,
        // cancels the execution
        result.whenComplete((r, e) -> {
            if (e instanceof CancellationException) {
                inFlight.remove(executionInput);
                cancel(executionInput);
            }
        });
        if (threads != null) {
            // the deadline may pass while a synchronous data fetcher runs, before the result is
            // returned: the execution is cancelled at once, and is not started if it already passed
            threads.onStop(() -> {
                inFlight.remove(executionInput);
                cancel(executionInput);
            });
        }
        CompletableFuture<ExecutionResult> execution;
        Integer maxDocumentLength = configuration.getLimits().getMaxDocumentLength();
        if (executionInput.isCancelled()) {
            // the deadline passed, or the result was cancelled, while an interceptor or a customizer ran
            result.cancel(false);
            return result;
        } else if (maxDocumentLength != null && executionInput.getQuery().length() > maxDocumentLength) {
            // checked before the document is parsed
            inFlight.remove(executionInput);
            result.complete(errorMapper.notExecutedResult(GraphQLErrorType.BAD_REQUEST,
                    "The document is longer than the maximum of " + maxDocumentLength + " characters"));
            return result;
        } else if (threads != null && !threads.isCurrent()) {
            // a request that has a deadline, which an asynchronous interceptor or customizer passed
            // on from a thread of its own: GraphQL Java runs synchronous data fetchers on the thread
            // that starts the execution, so it starts on one of the request's own threads
            execution = startOnOwnThread(threads, result, () -> startExecution(executionInput, request, propagatedContext));
        } else {
            execution = startExecution(executionInput, request, propagatedContext);
        }
        // the exception handlers and resolvers run in the context of the request too, on the thread
        // that completed the last value the execution waited for
        execution.whenComplete((executionResult, e) -> continueIn(propagatedContext, result,
                () -> completeExecution(result, executionInput, release, pending, threads, executionResult, e)));
        return result;
    }

    /**
     * The incremental payloads of an execution, within what is left of the request's deadline,
     * with their errors mapped. They cancel the execution when they are cancelled, and release
     * its registry once they end.
     */
    private ExecutionResult payloads(IncrementalExecutionResult incremental, ExecutionInput executionInput,
                                     @Nullable FetchEnvironments environments, Runnable release,
                                     @Nullable PendingPayloads pending, @Nullable OwnThreads threads,
                                     AtomicReference<@Nullable Runnable> discardOut) {
        // the deferred fragments are fetched, and their errors mapped, in the context of the request,
        // whichever thread subscribes to the payloads, asks for more, cancels them or gives them
        PropagatedContext context = PropagatedContext.getOrEmpty();
        Flux<DelayedIncrementalPartialResult> source = ContextFlux.inCurrent(incremental.getIncrementalItemPublisher());
        DeferredFragments fragments = executionInput.getGraphQLContext().get(DeferredFragments.KEY);
        // the deadline of payloads that no one has subscribed to yet, which the sweeper keeps
        AtomicReference<TimeoutSweeper.@Nullable Entry> unsubscribed = new AtomicReference<>();
        Runnable end = once(() -> {
            inFlight.remove(executionInput);
            TimeoutSweeper.Entry entry = unsubscribed.get();
            if (entry != null) {
                entry.complete();
                entry.done();
            }
            release.run();
        });
        AtomicBoolean subscribed = new AtomicBoolean();
        AtomicBoolean cancelled = new AtomicBoolean();
        StopSignal stop = new StopSignal();
        Observations observing = executionInput.getGraphQLContext().get(Observations.class);
        // the payloads as the caller gets them, unless an interceptor gives others
        AtomicReference<@Nullable Publisher<?>> given = new AtomicReference<>();
        Runnable endOnShutdown = once(() -> {
            end.run();
            if (observing != null) {
                observing.end(given.get(), errorMapper.mapErrors(shutDown(fragments), environments));
            }
        });
        Flux<DelayedIncrementalPartialResult> payloads = stop.end(
                        (threads == null ? source : withinDeadline(source, executionInput, fragments, threads, unsubscribed))
                                // a payload that cancelling a pending fetch completes, as the
                                // payloads are cancelled, is not delivered
                                .filter(payload -> !cancelled.get()),
                        subscribed,
                        () -> {
                            cancel(executionInput);
                            endOnShutdown.run();
                        },
                        () -> shutDown(fragments))
                .map(payload -> StreamErrors.signalled(context, () -> errorMapper.mapErrors(payload, environments)))
                // no payload follows one whose errors could not be mapped
                .doOnError(error -> cancel(executionInput))
                .doOnSubscribe(subscription -> subscribed.set(true))
                .doOnCancel(() -> {
                    cancelled.set(true);
                    cancel(executionInput);
                })
                .doFinally(signal -> end.run());
        given.set(payloads);
        // payloads that no one subscribes to, because an interceptor replaced the result, are
        // discarded once the request completes
        Flux<DelayedIncrementalPartialResult> discarded = payloads;
        Runnable discard = once(() -> {
            // the hooks of the payloads run only for a subscriber: one subscribes and cancels,
            // which cancels the execution. It subscribes first, as GraphQL Java gives the payloads
            // of a cancelled execution to no subscriber
            ExecutionResults.cancelUnsubscribed(discarded);
            stop.discarded();
            cancel(executionInput);
            end.run();
        });
        discardOut.set(discard);
        Runnable shutDown = shutDown(stop, subscribed, discard, executionInput, endOnShutdown);
        endOnClose(executionInput, shutDown);
        if (threads != null) {
            endUnsubscribed(source, executionInput, threads, unsubscribed, () -> {
                end.run();
                if (observing != null) {
                    observing.endUnsubscribed(given.get(), errorMapper.mapErrors(timedOut(fragments, threads), environments));
                }
            }, shutDown);
        }
        if (pending != null) {
            pending.add(payloads, subscribed, discard);
        }
        return IncrementalExecutionResultImpl.fromIncrementalExecutionResult(incremental)
                .incrementalItemPublisher(payloads)
                .build();
    }

    /**
     * Keeps the request's deadline for payloads that no one has subscribed to: the initial result
     * ended the request for the sweeper, and the timer of the payloads runs only for a subscriber.
     * Once it passes, the execution is cancelled, its registry released and the observations of
     * the request completed, and a caller that subscribes later gets the timeout.
     */
    private void endUnsubscribed(Publisher<?> source, ExecutionInput executionInput, OwnThreads threads,
                                 AtomicReference<TimeoutSweeper.@Nullable Entry> unsubscribed, Runnable end, Runnable shutDown) {
        TimeoutSweeper sweeper = timeoutSweeper();
        if (sweeper == null) {
            // closed, which ends the payloads
            return;
        }
        CompletableFuture<ExecutionResult> expired = new CompletableFuture<>();
        TimeoutSweeper.Entry entry = sweeper.register(expired, null, threads.timeout(), threads.deadlineNanos(), null);
        unsubscribed.set(entry);
        // only the sweeper completes it
        expired.whenComplete((result, error) -> {
            if (!entry.isTimedOut()) {
                shutDown.run();
                return;
            }
            try {
                // what instruments the operation ends with its payloads
                ExecutionResults.cancelUnsubscribed(source);
                threads.stop();
                cancel(executionInput);
                threads.interrupt();
            } finally {
                end.run();
            }
        });
    }

    /**
     * Has closing the executor run what ends the events or the payloads of an execution, or runs
     * it now if the executor is closed already.
     */
    private void endOnClose(ExecutionInput executionInput, Runnable shutDown) {
        inFlight.put(executionInput, shutDown);
        if (closed) {
            endOnClose(executionInput);
        }
    }

    private void endOnClose(ExecutionInput executionInput) {
        Runnable shutDown = inFlight.remove(executionInput);
        if (shutDown == null) {
            return;
        }
        try {
            shutDown.run();
        } catch (RuntimeException e) {
            // the others are still ended
            LOG.warn(NOT_ENDED, e);
        }
    }

    /**
     * @return what ends the events or the payloads of an execution when the executor closes, once:
     * it cancels their source, tells whoever subscribed to them, cancels the execution and
     * releases its registry, whether or not anyone subscribed or asks for more
     */
    private static Runnable shutDown(StopSignal stop, AtomicBoolean subscribed, Runnable discard, ExecutionInput executionInput,
                                     Runnable release) {
        return once(() -> {
            try {
                stop.stop();
                if (!subscribed.get()) {
                    discard.run();
                }
                cancel(executionInput);
            } finally {
                release.run();
            }
        });
    }

    /**
     * The payloads, ended with a timeout error once the request's deadline passes: the deadline
     * is one for the whole request, and each payload waits only for what is left of it.
     */
    private static Flux<DelayedIncrementalPartialResult> withinDeadline(Flux<DelayedIncrementalPartialResult> payloadSource,
                                                                         ExecutionInput executionInput,
                                                                         @Nullable DeferredFragments fragments,
                                                                         OwnThreads threads,
                                                                         AtomicReference<TimeoutSweeper.@Nullable Entry> unsubscribed) {
        long deadlineNanos = threads.deadlineNanos();
        // what is left is measured when the payloads are subscribed, which a caller may do well
        // after it got the initial result, and again after each payload
        Flux<DelayedIncrementalPartialResult> payloads = Flux.defer(() -> {
            TimeoutSweeper.Entry entry = unsubscribed.get();
            if (entry != null) {
                // from here on the timer below keeps the deadline, unless the sweeper was first
                entry.complete();
                if (entry.isTimedOut()) {
                    return Flux.error(new TimeoutException());
                }
                entry.done();
            }
            if (System.nanoTime() - deadlineNanos >= 0) {
                // the deadline passed before the subscription: the timeout ends the payloads at
                // once, though one is ready. The source is subscribed and cancelled, so that its
                // hooks still run
                ExecutionResults.cancelUnsubscribed(payloadSource);
                return Flux.error(new TimeoutException());
            }
            return payloadSource.timeout(Mono.delay(untilDeadline(deadlineNanos)), payload -> Mono.delay(untilDeadline(deadlineNanos)))
                    // a payload that arrives once the deadline has passed, before the timer fires,
                    // is not delivered either, and its fragments are reported as timed out
                    .handle((payload, sink) -> {
                        if (System.nanoTime() - deadlineNanos >= 0) {
                            sink.error(new TimeoutException());
                        } else {
                            if (fragments != null) {
                                fragments.delivered(payload);
                            }
                            sink.next(payload);
                        }
                    });
        });
        return payloads.onErrorResume(TimeoutException.class, t -> {
            // the deferred fragments in progress are stopped, as the rest of the request would be
            threads.stop();
            cancel(executionInput);
            threads.interrupt();
            return Mono.just(timedOut(fragments, threads));
        });
    }

    private static DelayedIncrementalPartialResult timedOut(@Nullable DeferredFragments fragments, OwnThreads threads) {
        return unfinished(fragments, "The operation did not complete within " + threads.timeout(), GraphQLErrorType.TIMEOUT);
    }

    private static DelayedIncrementalPartialResult shutDown(@Nullable DeferredFragments fragments) {
        return unfinished(fragments, TimeoutSweeper.SHUTDOWN_MESSAGE, GraphQLErrorType.UNAVAILABLE);
    }

    /**
     * @return the last result of an operation that ends before its payloads: an error for each
     * deferred fragment that was not delivered, at its path, or one without a path if none is known
     */
    private static DelayedIncrementalPartialResult unfinished(@Nullable DeferredFragments fragments, String message, GraphQLErrorType type) {
        List<DeferredFragments.Fragment> pending = fragments == null ? List.of() : fragments.pending();
        List<IncrementalPayload> payloads = new ArrayList<>(Math.max(1, pending.size()));
        if (pending.isEmpty()) {
            payloads.add(DeferPayload.newDeferredItem()
                    .errors(List.of(GraphqlErrorBuilder.newError().message(message).errorType(type).build()))
                    .build());
        }
        for (DeferredFragments.Fragment fragment : pending) {
            payloads.add(DeferPayload.newDeferredItem()
                    .path(fragment.path())
                    .label(fragment.label())
                    .errors(List.of(GraphqlErrorBuilder.newError()
                            .message(message)
                            .errorType(type)
                            .path(fragment.path())
                            .build()))
                    .build());
        }
        return DelayedIncrementalPartialResultImpl.newIncrementalExecutionResult()
                .incrementalItems(payloads)
                .hasNext(false)
                .build();
    }

    /**
     * @return an action that runs the given one the first time it runs, and does nothing after
     */
    private static Runnable once(Runnable action) {
        AtomicBoolean ran = new AtomicBoolean();
        return () -> {
            if (ran.compareAndSet(false, true)) {
                action.run();
            }
        };
    }

    private static Duration untilDeadline(long deadlineNanos) {
        return Duration.ofNanos(Math.max(0, deadlineNanos - System.nanoTime()));
    }

    private void endWithShutdownError(CompletableFuture<ExecutionResult> result) {
        try {
            result.complete(errorMapper.notExecutedResult(GraphQLErrorType.UNAVAILABLE, TimeoutSweeper.SHUTDOWN_MESSAGE));
        } catch (RuntimeException e) {
            LOG.error(NOT_ENDED, e);
        }
    }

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

    /**
     * @return the sweeper that times out the requests, created when a request first needs it, or
     * {@code null} once the executor is closed
     */
    @Nullable TimeoutSweeper timeoutSweeper() {
        TimeoutSweeper sweeper = timeoutSweeper;
        if (sweeper == null) {
            synchronized (timeoutLock) {
                sweeper = timeoutSweeper;
                if (sweeper == null && !closed) {
                    sweeper = new TimeoutSweeper(TimeoutSweeper.DEFAULT_LINGER, timeoutExecutor, errorMapper::notExecutedResult);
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
     * left to complete. The events of subscriptions and the incremental payloads still being
     * delivered are ended too, with an error of the same classification: their source is
     * cancelled and their registry released, whether or not the caller cancels them. Each is
     * ended on a thread of its own, as its subscriber may block: closing waits for them, and for
     * the requests, for a limited time.
     */
    @Override
    @PreDestroy
    public void close() {
        long deadline = System.nanoTime() + TimeoutSweeper.DEFAULT_CLOSE_WAIT.toNanos();
        TimeoutSweeper sweeper;
        synchronized (timeoutLock) {
            closed = true;
            sweeper = timeoutSweeper;
            timeoutSweeper = null;
        }
        // one that is added meanwhile sees that the executor is closed
        List<CompletableFuture<Void>> ending = new ArrayList<>();
        for (ExecutionInput executionInput : inFlight.keySet()) {
            ending.add(CompletableFuture.runAsync(() -> endOnClose(executionInput), TimeoutSweeper.shutdownCompleter()));
        }
        if (sweeper != null) {
            sweeper.close();
        }
        try {
            CompletableFuture.allOf(ending.toArray(CompletableFuture[]::new))
                    .get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            LOG.debug("The subscribers of operations in flight were still being told that the executor closed");
        } catch (ExecutionException e) {
            LOG.warn(NOT_ENDED, e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Runs an action in the context of the request, whatever thread it runs on.
     *
     * @param context the context of the request, if it has one
     * @param action  the action
     */
    private static void runIn(@Nullable PropagatedContext context, Runnable action) {
        (context == null ? PropagatedContext.empty() : context).propagate(action);
    }

    /**
     * Runs the rest of a request in its context, on the thread that completed what it waited for.
     * The request fails with whatever the action, or restoring the context, throws, which nothing
     * else would tell it.
     *
     * @param context the context of the request, if it has one
     * @param result  the result of the request
     * @param action  the rest of the request, which completes the result
     */
    private static void continueIn(@Nullable PropagatedContext context, CompletableFuture<ExecutionResult> result, Runnable action) {
        try {
            runIn(context, action);
        } catch (Throwable e) {
            result.completeExceptionally(e);
        }
    }

    /**
     * Completes the result of a request with that of its execution, with its errors mapped.
     */
    private void completeExecution(CompletableFuture<ExecutionResult> result, ExecutionInput executionInput, Runnable release,
                                   @Nullable PendingPayloads pending, @Nullable OwnThreads threads,
                                   @Nullable ExecutionResult executionResult, @Nullable Throwable error) {
        // once the sweeper owns the timeout the errors are not mapped, which would run the
        // exception resolvers for nothing
        if (result.isDone() || threads != null && threads.isEnded()) {
            inFlight.remove(executionInput);
            return;
        }
        try {
            FetchEnvironments environments = executionInput.getGraphQLContext().get(FetchEnvironments.KEY);
            ExecutionResult mapped = error != null
                    ? errorMapper.failed(StreamErrors.unwrap(error))
                    : errorMapper.mapErrors(executionResult, environments);
            // what discards the payloads or events, once, whether the request completed before
            // they were added to those pending or before they were delivered
            AtomicReference<@Nullable Runnable> discard = new AtomicReference<>();
            if (mapped instanceof IncrementalExecutionResult incremental
                    && incremental.getIncrementalItemPublisher() != null) {
                mapped = payloads(incremental, executionInput, environments, release, pending, threads, discard);
            } else if (mapped.isDataPresent() && mapped.getData() instanceof Publisher<?> source) {
                Flux<Object> events = events(source, executionInput, release, pending, discard);
                mapped = mapped.transform(builder -> builder.data(events));
            } else {
                inFlight.remove(executionInput);
                release.run();
            }
            Runnable discarded = discard.get();
            if (!result.complete(mapped) && discarded != null) {
                // cancelled as the errors were mapped: no one receives what was mapped
                discarded.run();
            }
        } catch (Throwable failure) {
            inFlight.remove(executionInput);
            release.run();
            result.completeExceptionally(failure);
        }
    }

    /**
     * The events of a subscription, which cancel the execution when they are cancelled, and
     * release its registry once they end.
     */
    private Flux<Object> events(Publisher<?> source, ExecutionInput executionInput, Runnable release,
                                @Nullable PendingPayloads pending, AtomicReference<@Nullable Runnable> discardOut) {
        AtomicBoolean subscribed = new AtomicBoolean();
        StopSignal stop = new StopSignal();
        // cancelling a pending fetch completes it, and GraphQL Java may then give an event as the
        // subscription is cancelled, which is not delivered
        Flux<Object> events = stop.end(Flux.<Object>from(source)
                                .doOnSubscribe(subscription -> subscribed.set(true))
                                .doOnCancel(() -> cancel(executionInput))
                                .filter(event -> !isCancelled(executionInput)),
                        subscribed,
                        () -> {
                            cancel(executionInput);
                            release.run();
                        },
                        () -> errorMapper.notExecutedResult(GraphQLErrorType.UNAVAILABLE, TimeoutSweeper.SHUTDOWN_MESSAGE))
                .doFinally(signal -> {
                    inFlight.remove(executionInput);
                    release.run();
                });
        Runnable discard = once(() -> {
            ExecutionResults.cancelUnsubscribed(events);
            stop.discarded();
        });
        discardOut.set(discard);
        endOnClose(executionInput, shutDown(stop, subscribed, discard, executionInput, release));
        if (pending != null) {
            // events that no one subscribes to, because an interceptor replaced the result, are
            // subscribed to and cancelled once the request completes, which cancels the execution
            // and releases its registry
            pending.add(events, subscribed, discard);
        }
        return events;
    }

    /**
     * Starts an execution on a thread of the request's own, unless its result completes first,
     * because it was cancelled, or the sweeper claims it.
     */
    private static CompletableFuture<ExecutionResult> startOnOwnThread(OwnThreads threads, CompletableFuture<ExecutionResult> result,
                                                                       Supplier<CompletableFuture<ExecutionResult>> execution) {
        CompletableFuture<ExecutionResult> started = new CompletableFuture<>();
        try {
            threads.start(() -> {
                if (result.isDone() || threads.isEnded()) {
                    // cancelled, or claimed by the sweeper, whose completer may not have completed
                    // the result yet, before its thread started
                    started.cancel(false);
                    return;
                }
                execution.get().whenComplete((executionResult, e) -> complete(started, executionResult, e));
            });
        } catch (Throwable e) {
            started.completeExceptionally(e);
        }
        return started;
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
            if (configuration.getTimeout() != null && Boolean.TRUE.equals(
                    executionInput.getGraphQLContext().get(ExperimentalApi.ENABLE_INCREMENTAL_SUPPORT))) {
                // the deferred fragments that a timeout ends are reported at their paths
                executionInput.getGraphQLContext().put(DeferredFragments.KEY, new DeferredFragments());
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
        GraphQL resolved = graphQL.get();
        if (resolved != null) {
            return resolved;
        }
        BeanDefinition<GraphQL> definition = beanContext.getBeanDefinition(GraphQL.class);
        resolved = beanContext.getBean(definition);
        if (definition.isSingleton()) {
            // only a singleton is held: a bean of another scope is resolved for each request
            graphQL.set(resolved);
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
     * The execution of a request whose input a customizer changed, which cancelling the result
     * of the request cancels.
     */
    private static final class CustomizedExecution {
        private final CompletableFuture<ExecutionResult> result;
        private final AtomicReference<@Nullable ExecutionInput> executing = new AtomicReference<>();
        private final AtomicReference<@Nullable CompletableFuture<ExecutionResult>> started = new AtomicReference<>();

        CustomizedExecution(CompletableFuture<ExecutionResult> result) {
            this.result = result;
        }

        /**
         * Starts the execution, whose result completes that of the request.
         *
         * @param input     the input that the customizer gave
         * @param execution executes the input
         */
        void start(ExecutionInput input, Supplier<CompletableFuture<ExecutionResult>> execution) {
            // the input is known before GraphQL Java runs, which can run synchronous data
            // fetchers on this thread, so that cancelling the result meanwhile reaches it
            executing.set(input);
            if (result.isCancelled()) {
                input.cancel();
                return;
            }
            CompletableFuture<ExecutionResult> inner = execution.get();
            started.set(inner);
            // a result that completes once this one was cancelled, even at once, is discarded
            inner.whenComplete((executionResult, e) -> deliver(result, executionResult, e));
            if (result.isCancelled()) {
                cancel();
            }
        }

        void cancel() {
            CompletableFuture<ExecutionResult> inner = started.get();
            if (inner != null) {
                inner.cancel(false);
            }
            ExecutionInput input = executing.get();
            if (input != null) {
                input.cancel();
            }
        }
    }

    /**
     * The context that an interceptor was called in, for the rest of the chain. An interceptor that
     * waits for a value proceeds on the thread that completes it, which runs in no context, or in
     * that of whatever else it serves, such as another request.
     */
    private static final class InterceptorContext {
        private final PropagatedContext called = PropagatedContext.getOrEmpty();
        private final Thread caller = Thread.currentThread();
        /**
         * Whether the interceptor returned. Only the thread that called it reads and writes it.
         */
        private boolean returned;

        CompletionStage<ExecutionResult> proceed(Supplier<CompletionStage<ExecutionResult>> next) {
            PropagatedContext current = PropagatedContext.getOrEmpty();
            // the interceptor chose the context that it proceeds in before it returns, and one
            // that has every element of its own later: it added the others
            boolean chosen = Thread.currentThread() == caller && !returned
                    || current.getAllElements().containsAll(called.getAllElements());
            return chosen ? next.get() : called.propagate(next);
        }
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
        private final Duration timeout;
        private final long deadlineNanos;
        /**
         * The request's entry in the sweeper, through which the sweeper claims it to end it.
         */
        private volatile TimeoutSweeper.@Nullable Entry deadline;
        private volatile boolean stopped;

        /**
         * @param starter       what starts the request's tasks, each on a new thread
         * @param timeout       the timeout of the request
         * @param deadlineNanos when the deadline passes, as {@link System#nanoTime()}
         */
        OwnThreads(Executor starter, Duration timeout, long deadlineNanos) {
            this.starter = starter;
            this.timeout = timeout;
            this.deadlineNanos = deadlineNanos;
        }

        /**
         * @return the timeout of the request
         */
        Duration timeout() {
            return timeout;
        }

        /**
         * @return when the deadline of the request passes, as {@link System#nanoTime()}
         */
        long deadlineNanos() {
            return deadlineNanos;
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

    /**
     * Ends the events or the payloads of an execution from outside of their subscription.
     */
    private static final class StopSignal {

        private final Sinks.Empty<Void> signal = Sinks.empty();
        private volatile boolean stopped;
        private volatile boolean discarded;

        void stop() {
            stopped = true;
            signal.tryEmitEmpty();
        }

        /**
         * The events or payloads were subscribed to and cancelled, as no one receives them: whoever
         * subscribes later, such as to discard the result that carries them too, gets none, and
         * their source is not subscribed to again.
         */
        void discarded() {
            discarded = true;
        }

        /**
         * @param source     the events or payloads
         * @param subscribed whether anyone subscribed to them
         * @param onStop     runs once their source is cancelled, before the subscriber, which may
         *                   block or ask for nothing, is given the last
         * @param last       gives what tells the subscriber that they were ended
         * @param <T>        their type
         * @return the events or payloads, until {@link #stop()} cancels their source and gives the last
         */
        <T> Flux<T> end(Flux<T> source, AtomicBoolean subscribed, Runnable onStop, Supplier<T> last) {
            return Flux.defer(() -> {
                if (stopped && subscribed.get()) {
                    // discarded as they were stopped: the source is not subscribed to again
                    return Mono.just(last.get());
                }
                if (discarded) {
                    return Flux.empty();
                }
                AtomicBoolean terminated = new AtomicBoolean();
                return source.doOnTerminate(() -> terminated.set(true))
                        .doFinally(signalType -> {
                            if (stopped && signalType == SignalType.CANCEL) {
                                onStop.run();
                            }
                        })
                        .takeUntilOther(signal.asMono())
                        .concatWith(Mono.defer(() -> terminated.get() ? Mono.empty() : Mono.just(last.get())));
            });
        }
    }

    /**
     * The incremental payloads of the executions of a request, until the request completes: those
     * its result does not deliver are discarded then.
     */
    private static final class PendingPayloads {

        // guarded by this: what discards the payloads of each execution, and whether they were subscribed
        private final Map<Publisher<?>, Runnable> discards = new HashMap<>();
        // guarded by this
        private final Map<Publisher<?>, AtomicBoolean> subscriptions = new HashMap<>();
        // guarded by this: whether the request has completed, after which nothing it gives can
        // deliver payloads that are added
        private boolean finished;

        /**
         * Adds the payloads of an execution, or discards them at once if the request has completed
         * already: an interceptor that raced the execution against a fallback completed it with
         * another result.
         */
        void add(Publisher<?> payloads, AtomicBoolean subscribed, Runnable discard) {
            synchronized (this) {
                if (!finished) {
                    discards.put(payloads, discard);
                    subscriptions.put(payloads, subscribed);
                    return;
                }
            }
            discard.run();
        }

        /**
         * Gives the result of the request to its caller. The payloads it does not deliver are
         * discarded; if an interceptor gave payloads of its own, which may or may not subscribe to
         * those of the executions, the ones they never subscribed to are discarded once they end.
         *
         * @param result the result of the request
         * @return the result the caller gets
         */
        ExecutionResult deliver(ExecutionResult result) {
            Publisher<?> delivered = publisher(result);
            boolean own;
            synchronized (this) {
                own = delivered != null && !discards.containsKey(delivered) && !discards.isEmpty();
                if (own) {
                    finished = true;
                }
            }
            if (own) {
                if (result instanceof IncrementalExecutionResult incremental) {
                    Publisher<DelayedIncrementalPartialResult> items = incremental.getIncrementalItemPublisher();
                    return IncrementalExecutionResultImpl.fromIncrementalExecutionResult(incremental)
                            .incrementalItemPublisher(Flux.from(items).doFinally(signal -> discardUnsubscribed()))
                            .build();
                }
                Flux<?> events = Flux.from(delivered).doFinally(signal -> discardUnsubscribed());
                return result.transform(builder -> builder.data(events));
            }
            discardUnlessDelivered(result);
            return result;
        }

        /**
         * @return the incremental payloads or the subscription events that a result delivers, or
         * {@code null}
         */
        private static @Nullable Publisher<?> publisher(@Nullable ExecutionResult result) {
            if (result instanceof IncrementalExecutionResult incremental) {
                return incremental.getIncrementalItemPublisher();
            }
            return result != null && result.isDataPresent() && result.getData() instanceof Publisher<?> events ? events : null;
        }

        private void discardUnsubscribed() {
            List<Runnable> dropped = new ArrayList<>();
            synchronized (this) {
                discards.forEach((payloads, discard) -> {
                    AtomicBoolean subscribed = subscriptions.get(payloads);
                    if (subscribed == null || !subscribed.get()) {
                        dropped.add(discard);
                    }
                });
                discards.clear();
                subscriptions.clear();
            }
            for (Runnable discard : dropped) {
                discard.run();
            }
        }

        /**
         * @param result the result of the request, or {@code null} when it failed
         */
        void discardUnlessDelivered(@Nullable ExecutionResult result) {
            List<Runnable> dropped;
            synchronized (this) {
                finished = true;
                Publisher<?> delivered = publisher(result);
                // a result without a payload or event publisher delivers none of them
                if (delivered != null) {
                    discards.remove(delivered);
                }
                dropped = new ArrayList<>();
                discards.forEach((payloads, discard) -> {
                    // payloads that an interceptor subscribed to, as one that took the first event,
                    // are its own to end: subscribing again would run the source a second time
                    AtomicBoolean subscribed = subscriptions.get(payloads);
                    if (subscribed == null || !subscribed.get()) {
                        dropped.add(discard);
                    }
                });
                discards.clear();
                subscriptions.clear();
            }
            for (Runnable discard : dropped) {
                discard.run();
            }
        }
    }

    /**
     * The observations of one request, which complete once.
     */
    private static final class Observations {
        private final List<GraphQLRequestObserver.Observation> observations;
        // the context of the request, which its observers are told of its end in
        private final PropagatedContext context;
        private final AtomicBoolean completed = new AtomicBoolean();
        private final List<GraphQLError> payloadErrors = Collections.synchronizedList(new ArrayList<>());
        /**
         * Whether the caller subscribed to the payloads, which then complete the observations.
         */
        private volatile boolean subscribed;
        // guarded by this: the initial result, once there is one
        private @Nullable IncrementalExecutionResult initial;
        // guarded by this: what ended the payloads of each execution before there was an initial result
        private final Map<Publisher<?>, DelayedIncrementalPartialResult> endedEarly = new IdentityHashMap<>(1);

        Observations(List<GraphQLRequestObserver.Observation> observations, PropagatedContext context) {
            this.observations = observations;
            this.context = context;
        }

        /**
         * Completes the observations, unless they already were.
         *
         * @param outcome how the request ended
         * @param result  the result, if the request completed with one
         * @param error   the error, if it failed or was cancelled
         */
        void complete(GraphQLRequestOutcome outcome, @Nullable ExecutionResult result, @Nullable Throwable error) {
            if (!completed.compareAndSet(false, true)) {
                return;
            }
            try {
                context.propagate(() -> completeEach(outcome, result, error));
            } catch (Throwable e) {
                LOG.warn("The context of a GraphQL request could not be restored for its observers", e);
            }
        }

        private void completeEach(GraphQLRequestOutcome outcome, @Nullable ExecutionResult result, @Nullable Throwable error) {
            for (GraphQLRequestObserver.Observation observation : observations) {
                try {
                    observation.complete(outcome, result, error);
                } catch (Throwable e) {
                    LOG.warn("Observer of a GraphQL request failed", e);
                }
            }
        }

        /**
         * Completes the observations of a request whose payloads ended before the caller
         * subscribed to them.
         *
         * @param payloads the payloads of an execution of the request
         * @param last     what the caller gets if it subscribes
         */
        void endUnsubscribed(Publisher<?> payloads, DelayedIncrementalPartialResult last) {
            if (!subscribed) {
                end(payloads, last);
            }
        }

        /**
         * Completes the observations of a request whose payloads ended, whether or not the caller
         * subscribed to them or asks for the last. The payloads that an interceptor replaced with
         * its own do not end the request: those the caller got complete the observations.
         *
         * @param payloads the payloads of an execution of the request
         * @param last     the last payload
         */
        void end(Publisher<?> payloads, DelayedIncrementalPartialResult last) {
            IncrementalExecutionResult first;
            synchronized (this) {
                first = initial;
                if (first == null) {
                    endedEarly.put(payloads, last);
                    return;
                }
            }
            if (first.getIncrementalItemPublisher() == payloads && !completed.get()) {
                addErrors(last);
                completeWith(first);
            }
        }

        private void addErrors(DelayedIncrementalPartialResult payload) {
            if (payload.getIncremental() != null) {
                for (IncrementalPayload item : payload.getIncremental()) {
                    if (item.getErrors() != null) {
                        payloadErrors.addAll(item.getErrors());
                    }
                }
            }
        }

        private void completeWith(ExecutionResult first) {
            ExecutionResult whole;
            synchronized (payloadErrors) {
                whole = ExecutionResult.newExecutionResult().from(first).addErrors(payloadErrors).build();
            }
            complete(GraphQLRequestOutcome.of(whole, null), whole, null);
        }

        /**
         * @param initial the initial result of an operation that defers fragments
         * @return the result, whose payloads complete the observations once the last is
         * delivered, with the errors of the initial result and of every payload, or once they
         * are cancelled or fail
         */
        ExecutionResult untilLastPayload(IncrementalExecutionResult initial) {
            Publisher<?> delivered = initial.getIncrementalItemPublisher();
            DelayedIncrementalPartialResult ended;
            synchronized (this) {
                this.initial = initial;
                ended = endedEarly.remove(delivered);
                endedEarly.clear();
            }
            if (ended != null) {
                end(delivered, ended);
            }
            Flux<DelayedIncrementalPartialResult> payloads = Flux.from(initial.getIncrementalItemPublisher())
                    .doOnSubscribe(subscription -> subscribed = true)
                    .doOnNext(this::addErrors)
                    .doOnComplete(() -> completeWith(initial))
                    .doOnError(error -> complete(GraphQLRequestOutcome.of(null, error), initial, error))
                    .doOnCancel(() -> complete(GraphQLRequestOutcome.CANCELLED, initial,
                            new CancellationException("The incremental payloads were cancelled")));
            return IncrementalExecutionResultImpl.fromIncrementalExecutionResult(initial)
                    .incrementalItemPublisher(payloads)
                    .build();
        }
    }
}
