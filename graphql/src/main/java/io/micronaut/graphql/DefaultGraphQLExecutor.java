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
import io.micronaut.core.async.propagation.ReactorPropagation;
import io.micronaut.core.order.OrderUtil;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.context.ServerRequestContext;
import io.micronaut.inject.BeanDefinition;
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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * The default {@link GraphQLExecutor}.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Singleton
@RequiresGraphQL
@SuppressWarnings("deprecation")
public class DefaultGraphQLExecutor implements GraphQLExecutor {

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
    private final AtomicReference<@Nullable GraphQL> graphQL = new AtomicReference<>();
    private volatile @Nullable Boolean refreshable;
    @SuppressWarnings("java:S3077") // volatile publishes the reference, and what it refers to is safe to share
    private volatile @Nullable List<GraphQLRequestObserver> observers;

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
        CompletionStage<ExecutionResult> stage;
        try {
            // the observations are put into the context of the input that is executed, whatever
            // request an interceptor passes on, such as one it builds itself
            stage = deadline(request, context);
        } catch (Throwable e) {
            stage = CompletableFuture.failedFuture(e);
        }
        // the stage itself is returned, so that cancelling it completes the observations too, in the
        // context of the request, on whatever thread ends it, such as that of the timeout
        PropagatedContext propagatedContext = PropagatedContext.getOrEmpty();
        stage.whenComplete((result, error) -> {
            GraphQLRequestOutcome outcome = GraphQLRequestOutcome.of(result, error);
            try {
                ContextCleanup.run(propagatedContext, () -> complete(observations, outcome, result, error));
            } catch (Throwable e) {
                // of the context, as the failure of an observer is caught
                LOG.warn("The context of a GraphQL request could not be left after its observers were told", e);
            }
        });
        return stage;
    }

    private static void complete(List<GraphQLRequestObserver.Observation> observations, GraphQLRequestOutcome outcome,
                                 @Nullable ExecutionResult result, @Nullable Throwable error) {
        for (GraphQLRequestObserver.Observation observation : observations) {
            try {
                observation.complete(outcome, result, error);
            } catch (Throwable e) {
                LOG.warn("Observer of a GraphQL request failed", e);
            }
        }
    }

    private List<GraphQLRequestObserver> observers() {
        List<GraphQLRequestObserver> resolved = observers;
        if (resolved == null) {
            resolved = sorted(new ArrayList<>(beanContext.getBeansOfType(GraphQLRequestObserver.class)));
            observers = resolved;
        }
        return resolved;
    }

    /**
     * Executes a request within its deadline, if a timeout is configured.
     */
    private CompletionStage<ExecutionResult> deadline(GraphQLRequest request, @Nullable Map<Object, Object> observed) {
        Duration timeout = configuration.getTimeout();
        return timeout == null ? chain(request, null, observed) : execute(request, timeout, observed);
    }

    /**
     * Executes a request that has a deadline, which counts from now: the interceptors, the
     * customizer and the execution all run within it. They start on a thread of their own, so
     * that the result, which the deadline completes, is returned before an interceptor or a data
     * fetcher that blocks returns.
     */
    private CompletionStage<ExecutionResult> execute(GraphQLRequest request, Duration timeout, @Nullable Map<Object, Object> observed) {
        OwnThreads threads = new OwnThreads();
        CompletableFuture<ExecutionResult> result = new CompletableFuture<>();
        ExecutionResult timedOut = errorMapper.notExecutedResult(GraphQLErrorType.TIMEOUT,
                "The operation did not complete within " + timeout);
        result.completeOnTimeout(timedOut, timeout.toMillis(), TimeUnit.MILLISECONDS);
        AtomicReference<@Nullable CompletionStage<ExecutionResult>> chained = new AtomicReference<>();
        // timing out, or cancelling the result, for example because the client went away, cancels
        // the interceptor, the customizer or the execution in progress, and then interrupts the
        // request's threads, e.g. a data fetcher blocked on I/O: GraphQL Java starts no further
        // data fetcher of a cancelled execution
        result.whenComplete((r, e) -> {
            if (r == timedOut || e instanceof CancellationException) {
                threads.stop();
                CompletionStage<ExecutionResult> stage = chained.get();
                if (stage != null) {
                    cancelQuietly(stage);
                }
                threads.interrupt();
            }
        });
        try {
            threads.start(() -> {
                CompletionStage<ExecutionResult> stage;
                try {
                    stage = chain(request, threads, observed);
                } catch (Throwable e) {
                    result.completeExceptionally(e);
                    return;
                }
                chained.set(stage);
                if (result.isDone()) {
                    // timed out or cancelled while the chain started
                    cancelQuietly(stage);
                } else {
                    stage.whenComplete((executionResult, e) -> complete(result, executionResult, e));
                }
            });
        } catch (Throwable e) {
            result.completeExceptionally(e);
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
        PropagatedContext propagatedContext = PropagatedContext.getOrEmpty();
        CompletionStage<ExecutionResult> stage = proceed(0, request, request.getAllowedOperations(), proceeded, threads, observed);
        CompletableFuture<ExecutionResult> result = new CompletableFuture<>();
        stage.whenComplete((executionResult, e) -> {
            try {
                // an interceptor may answer with errors of its own, which no execution mapped
                complete(result, executionResult == null ? null : errorMapper.withCodeExtension(executionResult), e);
            } catch (RuntimeException | Error failure) {
                result.completeExceptionally(failure);
            }
        });
        result.whenComplete((r, e) -> {
            if (e instanceof CancellationException) {
                ContextCleanup.run(propagatedContext, () -> {
                    cancelQuietly(stage);
                    proceeded.cancel();
                });
            }
        });
        return result;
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
                                                     @Nullable Proceeded proceeded, @Nullable OwnThreads threads,
                                                     @Nullable Map<Object, Object> observed) {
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
            return executeRequest(restricted, threads, observed);
        }
        Set<OperationDefinition.Operation> restrictedOperations = restricted.getAllowedOperations();
        InterceptorContext context = new InterceptorContext();
        try {
            return interceptors.get(index).intercept(restricted, next -> {
                if (proceeded == null) {
                    return context.proceed(() -> proceed(index + 1, next, restrictedOperations, null, threads, observed));
                }
                if (proceeded.isCancelled()) {
                    // the result was cancelled before the interceptor proceeded
                    return CompletableFuture.failedFuture(new CancellationException("The operation was cancelled"));
                }
                CompletionStage<ExecutionResult> stage = context.proceed(
                        () -> proceed(index + 1, next, restrictedOperations, proceeded, threads, observed));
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
        } catch (Throwable e) {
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
        // cancelling the result cancels the execution, and releases the registry: the action above
        // is skipped once the result it would complete is cancelled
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
            return execute(executionInput, request, release, threads, propagatedContext);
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
                    execution.start(input, () -> execute(input, request, release, threads, propagatedContext));
                });
            }
        });
        // cancelling the result cancels the stage in progress: the customizer, or the execution
        result.whenComplete((r, e) -> {
            if (e instanceof CancellationException) {
                ContextCleanup.run(contextOf(propagatedContext), () -> {
                    customized.cancel(false);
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
        Runnable cancel = () -> ContextCleanup.run(contextOf(propagatedContext), () -> {
            executionInput.cancel();
            fetches.cancel();
        });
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
                () -> completeExecution(result, executionInput, fetches, cancel, release, executionResult, e)));
        return result;
    }

    /**
     * Runs an action in the context of the request, whatever thread it runs on.
     *
     * @param context the context of the request, if it has one
     * @param action  the action
     */
    private static void runIn(@Nullable PropagatedContext context, Runnable action) {
        contextOf(context).propagate(action);
    }

    /**
     * @return the context of a request, or the empty one, rather than that of the thread, if it has none
     */
    private static PropagatedContext contextOf(@Nullable PropagatedContext context) {
        return context == null ? PropagatedContext.empty() : context;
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
    private void completeExecution(CompletableFuture<ExecutionResult> result, ExecutionInput executionInput, InFlightFetches fetches,
                                   Runnable cancel, Runnable release, @Nullable ExecutionResult executionResult,
                                   @Nullable Throwable error) {
        if (result.isDone()) {
            return;
        }
        try {
            ExecutionResult mapped = error != null
                    ? errorMapper.failed(StreamErrors.unwrap(error))
                    : errorMapper.mapErrors(withoutCancelledEvents(
                                    GraphQLErrorMapper.sourceFailuresAsEvents(executionResult, executionInput.getGraphQLContext()), fetches),
                            executionInput.getGraphQLContext().get(FetchEnvironments.KEY));
            if (mapped.isDataPresent() && mapped.getData() instanceof Publisher<?> events) {
                // an event whose errors were being mapped as the subscription was cancelled is not
                // delivered either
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
    }

    /**
     * Drops the events that GraphQL Java gives once a subscription is cancelled: cancelling a
     * pending fetch completes it, and with it the event that waits for it. No one receives such an
     * event, so its errors, which are those of the cancellation, are neither resolved nor logged.
     */
    private static ExecutionResult withoutCancelledEvents(ExecutionResult executionResult, InFlightFetches fetches) {
        if (executionResult.isDataPresent() && executionResult.getData() instanceof Publisher<?> events) {
            Flux<?> delivered = Flux.from(events).filter(event -> !fetches.isCancelled());
            return executionResult.transform(builder -> builder.data(delivered));
        }
        return executionResult;
    }

    /**
     * Starts an execution on a thread of the request's own, unless its result completes first,
     * because it was cancelled.
     */
    private static CompletableFuture<ExecutionResult> startOnOwnThread(OwnThreads threads, CompletableFuture<ExecutionResult> result,
                                                                       Supplier<CompletableFuture<ExecutionResult>> execution) {
        CompletableFuture<ExecutionResult> started = new CompletableFuture<>();
        try {
            threads.start(() -> {
                if (result.isDone()) {
                    // cancelled before it started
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
            if (result.isCancelled()) {
                cancel();
                return;
            }
            inner.whenComplete((executionResult, e) -> complete(result, executionResult, e));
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
        private final Set<Thread> running = ConcurrentHashMap.newKeySet();
        private final List<Runnable> onStop = new ArrayList<>(1);
        private volatile boolean stopped;

        /**
         * Runs a task on a new thread, unless the request was stopped.
         *
         * @param task the task
         */
        void start(Runnable task) {
            EXECUTION_STARTER.execute(PropagatedContext.wrapCurrent(() -> {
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
