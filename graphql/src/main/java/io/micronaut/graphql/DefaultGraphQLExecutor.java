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
import graphql.GraphQLContext;
import graphql.GraphqlErrorBuilder;
import graphql.incremental.IncrementalExecutionResult;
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

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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

    private final BeanContext beanContext;
    private final InterceptorChain interceptorChain;
    private final GraphQLExecutionInputCustomizer executionInputCustomizer;
    private final OperationDataLoaderSupport dataLoaderSupport;
    private final GraphQLExecutionConfiguration configuration;
    private final ExecutionInputs executionInputs;
    private final GraphQLErrorMapper errorMapper;
    private final @Nullable ParserOptions parserOptions;
    /**
     * What ends each execution that is delivering events or incremental payloads, or is about to,
     * when the executor closes.
     */
    private final Map<ExecutionInput, Runnable> inFlight = new ConcurrentHashMap<>();
    private final OperationStreams streams;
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
        this.beanContext = beanContext;
        this.executionInputCustomizer = executionInputCustomizer;
        this.dataLoaderSupport = new OperationDataLoaderSupport(beanContext, dataLoaderRegistry, dataLoaderRegistrars);
        this.configuration = configuration;
        this.errorMapper = new GraphQLErrorMapper(exceptionHandlers(beanContext),
                beanContext.findBean(GraphQLErrorMethods.class).orElse(null), sorted(exceptionResolvers),
                configuration.getErrors(), configuration.getLimits().getMaxErrors());
        this.parserOptions = parserOptions(configuration);
        this.executionInputs = new ExecutionInputs(dataLoaderSupport, configuration, rolesResolver, parserOptions);
        this.interceptorChain = new InterceptorChain(sorted(interceptors), configuration, errorMapper, this::executeRequest);
        this.streams = new OperationStreams(inFlight, errorMapper, this::timeoutSweeper);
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
        if (IncrementalResults.areAccepted(request, configuration)) {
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
        if (!IncrementalResults.areAccepted(request, configuration)) {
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
                ExecutionResults.deliver(result, observing.untilLastPayload(incremental), null);
            } else {
                observing.complete(GraphQLRequestOutcome.of(executionResult, error), executionResult, error);
                ExecutionResults.deliver(result, executionResult, error);
            }
        });
        result.whenComplete((r, e) -> {
            if (e instanceof CancellationException) {
                ExecutionResults.cancelQuietly(source);
                observing.complete(GraphQLRequestOutcome.CANCELLED, null, e);
            }
        });
        return result;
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
        return timeout == null ? interceptorChain.chain(request, null, observed) : execute(request, timeout, observed);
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
                    ExecutionResults.cancelQuietly(stage);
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
                    stage = interceptorChain.chain(request, threads, observed);
                } catch (Throwable e) {
                    if (deadline.complete()) {
                        result.completeExceptionally(e);
                    }
                    return;
                }
                chained.set(stage);
                if (result.isDone() || deadline.isEnded()) {
                    // timed out or cancelled while the chain started
                    ExecutionResults.cancelQuietly(stage);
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
                            ExecutionResults.deliver(result, executionResult, e);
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
            executionInput = executionInputs.executionInput(request, beanRegistry);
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

    private static <T> void complete(CompletableFuture<T> future, @Nullable T value, @Nullable Throwable error) {
        if (error != null) {
            future.completeExceptionally(error);
        } else {
            future.complete(value);
        }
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
                InFlightFetches.cancel(executionInput);
            }
        });
        if (threads != null) {
            // the deadline may pass while a synchronous data fetcher runs, before the result is
            // returned: the execution is cancelled at once, and is not started if it already passed
            threads.onStop(() -> {
                inFlight.remove(executionInput);
                InFlightFetches.cancel(executionInput);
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

    private void endWithShutdownError(CompletableFuture<ExecutionResult> result) {
        try {
            result.complete(errorMapper.notExecutedResult(GraphQLErrorType.UNAVAILABLE, TimeoutSweeper.SHUTDOWN_MESSAGE));
        } catch (RuntimeException e) {
            LOG.error(OperationStreams.NOT_ENDED, e);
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
        CompletableFuture<Void> ending = streams.close();
        if (sweeper != null) {
            sweeper.close();
        }
        try {
            ending.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            LOG.debug("The subscribers of operations in flight were still being told that the executor closed");
        } catch (ExecutionException e) {
            LOG.warn(OperationStreams.NOT_ENDED, e.getCause());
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
                mapped = streams.payloads(incremental, executionInput, environments, release, pending, threads, discard);
            } else if (mapped.isDataPresent() && mapped.getData() instanceof Publisher<?> source) {
                Flux<Object> events = streams.events(source, executionInput, release, pending, discard);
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
            boolean mayIntrospect = executionInputs.mayIntrospect(request, executionInput.getGraphQLContext());
            executionInputs.enforceLimits(executionInput, request, mayIntrospect);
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
            inner.whenComplete((executionResult, e) -> ExecutionResults.deliver(result, executionResult, e));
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
}
