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

import graphql.ExceptionWhileDataFetching;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.GraphQLContext;
import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import graphql.introspection.Introspection;
import graphql.language.OperationDefinition;
import graphql.parser.ParserOptions;
import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanProvider;
import io.micronaut.context.BeanRegistration;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.graphql.security.GraphQLRolesResolver;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.core.order.OrderUtil;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.context.ServerRequestContext;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.dataloader.DataLoaderRegistry;
import org.dataloader.instrumentation.DataLoaderInstrumentation;
import org.dataloader.instrumentation.ChainedDataLoaderInstrumentation;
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
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The default {@link GraphQLExecutor}.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Singleton
@SuppressWarnings("deprecation")
public class DefaultGraphQLExecutor implements GraphQLExecutor {

    private static final Logger LOG = LoggerFactory.getLogger(DefaultGraphQLExecutor.class);
    private static final Runnable NOTHING = () -> { };
    private static final Object CALLER_PROVIDER = new Object();

    private final BeanContext beanContext;
    private final List<GraphQLInterceptor> interceptors;
    private final List<GraphQLExceptionResolver> exceptionResolvers;
    private final GraphQLExecutionInputCustomizer executionInputCustomizer;
    private final @Nullable BeanProvider<DataLoaderRegistry> dataLoaderRegistry;
    private final List<DataLoaderRegistrar> dataLoaderRegistrars;
    private final GraphQLExecutionConfiguration configuration;
    private final @Nullable GraphQLRolesResolver rolesResolver;
    private final @Nullable ParserOptions parserOptions;
    private volatile @Nullable GraphQL graphQL;
    private volatile @Nullable Boolean refreshable;
    private volatile @Nullable List<DataLoaderInstrumentation> dataLoaderInstrumentations;
    /**
     * The bean definition of the registry provider, or {@link #CALLER_PROVIDER} for a provider that has none.
     */
    private volatile @Nullable Object dataLoaderRegistryDefinition;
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
        this.exceptionResolvers = sorted(exceptionResolvers);
        this.executionInputCustomizer = executionInputCustomizer;
        this.dataLoaderRegistry = dataLoaderRegistry;
        this.dataLoaderRegistrars = List.copyOf(dataLoaderRegistrars);
        this.configuration = configuration;
        Integer maxTokens = configuration.getLimits().getMaxTokens();
        this.parserOptions = maxTokens == null ? null : ParserOptions.getDefaultOperationParserOptions().transform(b -> b.maxTokens(maxTokens));
    }

    /**
     * @return the parser options documents are parsed with
     */
    ParserOptions getParserOptions() {
        return parserOptions == null ? ParserOptions.getDefaultOperationParserOptions() : parserOptions;
    }

    @Override
    public CompletionStage<ExecutionResult> execute(GraphQLRequest request) {
        return proceed(0, request, request.getAllowedOperations());
    }

    /**
     * Passes a request to the next interceptor, or executes it after the last. The operation
     * types a request may execute can only narrow along the chain: an interceptor that passes on
     * a request of its own, built without {@link GraphQLRequest#mutate()}, keeps the restriction
     * of the request it received, such as the query-only restriction of a GET request.
     */
    private CompletionStage<ExecutionResult> proceed(int index, GraphQLRequest request, Set<OperationDefinition.Operation> allowed) {
        GraphQLRequest restricted;
        try {
            restricted = restrict(request, allowed);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        if (restricted == null) {
            return CompletableFuture.completedFuture(notExecuted(GraphQLErrorType.OPERATION_NOT_ALLOWED,
                    "This request cannot execute any operation"));
        }
        if (index == interceptors.size()) {
            return executeRequest(restricted);
        }
        Set<OperationDefinition.Operation> restrictedOperations = restricted.getAllowedOperations();
        try {
            return interceptors.get(index).intercept(restricted, next -> proceed(index + 1, next, restrictedOperations));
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
            return notExecuted(GraphQLErrorType.PERSISTED_DOCUMENT_NOT_SUPPORTED, "Persisted documents are not supported");
        }
        return null;
    }

    static ExecutionResult notExecuted(GraphQLErrorType errorType, String message) {
        return ExecutionResult.newExecutionResult()
                .addError(GraphqlErrorBuilder.newError().message(message).errorType(errorType).build())
                .build();
    }

    private CompletionStage<ExecutionResult> executeRequest(GraphQLRequest request) {
        if (request.getDocument().isEmpty()) {
            ExecutionResult unsupported = persistedDocumentNotSupported(request);
            if (unsupported != null) {
                return CompletableFuture.completedFuture(unsupported);
            }
        }
        OperationRegistry operationRegistry;
        try {
            operationRegistry = operationRegistry();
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

    /**
     * The registry bean of an operation, and what releases it when the operation ends: the
     * registration of a bean that was created for the operation and has a lifecycle of its own,
     * such as a {@code @Prototype}, is destroyed, with the beans it depends on, so that their
     * pre-destroy methods, such as {@code close}, run. A singleton, a bean that a scope holds, a
     * scoped proxy, and a registry from a provider of the caller's own, which has no bean
     * definition, outlive the operation and are not released.
     */
    private OperationRegistry operationRegistry() {
        BeanProvider<DataLoaderRegistry> provider = dataLoaderRegistry;
        if (provider == null) {
            return OperationRegistry.NONE;
        }
        Object definition = dataLoaderRegistryDefinition;
        if (definition == null) {
            try {
                definition = provider.getDefinition();
            } catch (UnsupportedOperationException e) {
                // a provider of the caller's own, such as a lambda
                definition = CALLER_PROVIDER;
            }
            dataLoaderRegistryDefinition = definition;
        }
        if (!(definition instanceof BeanDefinition<?> beanDefinition) || beanDefinition.isSingleton()) {
            return new OperationRegistry(provider.get(), NOTHING);
        }
        @SuppressWarnings("unchecked")
        BeanRegistration<DataLoaderRegistry> registration = beanContext.getBeanRegistration((BeanDefinition<DataLoaderRegistry>) beanDefinition);
        if (!registration.hasOwnLifecycle()) {
            return new OperationRegistry(registration.bean(), NOTHING);
        }
        AtomicBoolean released = new AtomicBoolean();
        return new OperationRegistry(registration.bean(), () -> {
            if (released.compareAndSet(false, true)) {
                try {
                    beanContext.destroyBean(registration);
                } catch (RuntimeException e) {
                    LOG.warn("The data loader registry of an operation could not be destroyed", e);
                }
            }
        });
    }

    private CompletionStage<ExecutionResult> executeRequest(GraphQLRequest request, @Nullable DataLoaderRegistry beanRegistry,
                                                            Runnable release) {
        ExecutionInput executionInput;
        boolean mayIntrospect;
        try {
            executionInput = executionInput(request, beanRegistry);
            // decided once, here, for the input before and after a customizer changes it
            mayIntrospect = mayIntrospect(request, executionInput.getGraphQLContext());
            enforceLimits(executionInput, request, mayIntrospect);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        if (executionInputCustomizer.getClass() == DefaultGraphQLExecutionInputCustomizer.class) {
            // the built-in customizer returns the input unchanged
            return execute(executionInput, request, mayIntrospect, release);
        }
        @SuppressWarnings("unchecked")
        MutableHttpResponse<String> httpResponse = (MutableHttpResponse<String>) request.getHttpResponse();
        HttpRequest<?> httpRequest = request.getHttpRequest();
        CompletableFuture<ExecutionInput> customized;
        try {
            customized = Mono.from(executionInputCustomizer.customize(executionInput, httpRequest, httpResponse))
                    // a customizer may read the originating request from the Reactor context
                    .contextWrite(context -> httpRequest == null ? context : context.put(ServerRequestContext.KEY, httpRequest))
                    .toFuture();
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        CompletableFuture<ExecutionResult> result = new CompletableFuture<>();
        AtomicReference<@Nullable ExecutionInput> executing = new AtomicReference<>();
        customized.whenComplete((input, error) -> {
            if (error != null) {
                result.completeExceptionally(unwrap(error));
            } else if (input == null) {
                // a customizer that completes empty stops the request, as it did before 6.0
                result.complete(notExecuted(GraphQLErrorType.BAD_REQUEST, "The request was not executed"));
            } else {
                // the input is known before GraphQL Java runs, which can run synchronous data
                // fetchers on this thread, so that cancelling the result meanwhile reaches it
                executing.set(input);
                if (result.isCancelled()) {
                    input.cancel();
                    return;
                }
                execute(input, request, mayIntrospect, release).whenComplete((executionResult, e) -> complete(result, executionResult, e));
            }
        });
        // cancelling the result cancels the stage in progress: the customizer, or the execution
        result.whenComplete((r, e) -> {
            if (e instanceof CancellationException) {
                customized.cancel(false);
                ExecutionInput input = executing.get();
                if (input != null) {
                    input.cancel();
                }
            }
        });
        return result;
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
        DataLoaderRegistry registry = dataLoaderRegistry(request, beanRegistry);
        if (registry != null) {
            builder.dataLoaderRegistry(registry);
        }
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
     * The request's data loader registry: the application's registry bean, with the loaders of
     * the registrars added to a registry of their own, so that a registry bean that is not
     * request scoped is never changed.
     */
    private @Nullable DataLoaderRegistry dataLoaderRegistry(GraphQLRequest request, @Nullable DataLoaderRegistry registry) {
        if (dataLoaderRegistrars.isEmpty() && registry != null) {
            // used as it is, so that a registry such as a ScheduledDataLoaderRegistry keeps how
            // it dispatches; its own instrumentation is set when it is built
            return registry;
        }
        DataLoaderInstrumentation instrumentation = dataLoaderInstrumentation();
        if (dataLoaderRegistrars.isEmpty() && instrumentation == null) {
            return null;
        }
        DataLoaderRegistry registered = instrumentation == null
                ? new DataLoaderRegistry()
                // the loaders of the request, including those registered on first use, are instrumented
                : DataLoaderRegistry.newRegistry().instrumentation(instrumentation).build();
        for (DataLoaderRegistrar registrar : dataLoaderRegistrars) {
            registrar.registerDataLoaders(registered, request);
        }
        if (registry != null) {
            // as DataLoaderRegistry.combine does, the loaders of the registry bean win
            registry.getDataLoadersMap().forEach(registered::register);
        }
        return registered;
    }

    /**
     * @return the data loader instrumentation beans, chained, or {@code null} if there are none
     */
    private @Nullable DataLoaderInstrumentation dataLoaderInstrumentation() {
        List<DataLoaderInstrumentation> instrumentations = dataLoaderInstrumentations;
        if (instrumentations == null) {
            List<DataLoaderInstrumentation> beans = new ArrayList<>(beanContext.getBeansOfType(DataLoaderInstrumentation.class));
            OrderUtil.sort(beans);
            instrumentations = List.copyOf(beans);
            dataLoaderInstrumentations = instrumentations;
        }
        if (instrumentations.isEmpty()) {
            return null;
        }
        return instrumentations.size() == 1 ? instrumentations.get(0) : new ChainedDataLoaderInstrumentation(instrumentations);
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
        if (introspection.getRoles().isEmpty() || rolesResolver == null) {
            return true;
        }
        Collection<String> roles = rolesResolver.roles(request, context);
        return roles != null && roles.stream().anyMatch(introspection.getRoles()::contains);
    }

    private CompletableFuture<ExecutionResult> execute(ExecutionInput executionInput, GraphQLRequest request, boolean mayIntrospect,
                                                       Runnable release) {
        CompletableFuture<ExecutionResult> result = new CompletableFuture<>();
        // the deadline starts before execution, which runs synchronous data fetchers on this thread
        TimeoutSweeper.Entry deadline = deadline(result, executionInput);
        if (result.isDone() || deadline != null && deadline.isTimedOut()) {
            // the executor closed before the operation started, perhaps while an input customizer
            // ran: it is ended, and not started
            return result;
        }
        result.whenComplete((r, e) -> {
            if (deadline != null) {
                // the sweeper no longer holds the result
                deadline.done();
            }
            // cancelling the result, for example because the client went away, cancels the execution
            if (e instanceof CancellationException) {
                executionInput.cancel();
            }
        });
        CompletableFuture<ExecutionResult> execution;
        try {
            enforceLimits(executionInput, request, mayIntrospect);
            execution = graphQL().executeAsync(executionInput);
        } catch (RuntimeException e) {
            execution = CompletableFuture.failedFuture(e);
        }
        execution.whenComplete((executionResult, e) -> {
            // the sweeper may own the timeout before its completer completes the result: the
            // errors are then not mapped, which would run the exception resolvers for nothing
            if (result.isDone() || deadline != null && deadline.isTimedOut()) {
                return;
            }
            ExecutionResult mapped = null;
            RuntimeException failure = null;
            try {
                mapped = e != null ? failed(unwrap(e)) : mapErrors(executionResult);
                if (isSubscription(mapped)) {
                    Flux<?> events = Flux.from((Publisher<?>) mapped.getData()).doFinally(signal -> release.run());
                    mapped = mapped.transform(builder -> builder.data(events));
                }
            } catch (RuntimeException mappingFailure) {
                failure = mappingFailure;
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

    private ExecutionResult failed(Throwable e) {
        if (e instanceof GraphQLError graphQLError) {
            return ExecutionResult.newExecutionResult().addError(graphQLError).build();
        }
        if (e instanceof RuntimeException runtimeException) {
            throw runtimeException;
        }
        throw new CompletionException(e);
    }

    private static Throwable unwrap(Throwable e) {
        Throwable cause = e;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    private ExecutionResult mapErrors(ExecutionResult executionResult) {
        ExecutionResult mapped = executionResult;
        List<GraphQLError> errors = executionResult.getErrors();
        if (!errors.isEmpty()) {
            List<GraphQLError> mappedErrors = null;
            for (int i = 0; i < errors.size(); i++) {
                GraphQLError error = errors.get(i);
                if (error instanceof ExceptionWhileDataFetching fetchError) {
                    if (mappedErrors == null) {
                        mappedErrors = new ArrayList<>(errors.subList(0, i));
                    }
                    mappedErrors.add(resolve(fetchError.getException(), fetchError));
                } else if (mappedErrors != null) {
                    mappedErrors.add(error);
                }
            }
            if (mappedErrors != null) {
                List<GraphQLError> finalErrors = mappedErrors;
                mapped = executionResult.transform(builder -> builder.errors(finalErrors));
            }
        }
        if (mapped.isDataPresent() && mapped.getData() instanceof Publisher<?> events) {
            // a subscription: map the errors of each event
            Flux<ExecutionResult> mappedEvents = Flux.from(events).map(event ->
                    event instanceof ExecutionResult eventResult ? mapErrors(eventResult) : unexpectedEvent(event));
            return mapped.transform(builder -> builder.data(mappedEvents));
        }
        return mapped;
    }

    private static ExecutionResult unexpectedEvent(Object event) {
        throw new IllegalArgumentException("Subscription data is an invalid type " + event.getClass().getName() + " - expected to be an ExecutionResult");
    }

    private GraphQLError resolve(Throwable exception, GraphQLError error) {
        for (GraphQLExceptionResolver resolver : exceptionResolvers) {
            GraphQLError resolved = resolver.resolve(exception, error);
            if (resolved != null) {
                return resolved;
            }
        }
        if (exception instanceof GraphQLError graphQLError) {
            return GraphqlErrorBuilder.newError()
                    .message(graphQLError.getMessage())
                    .errorType(graphQLError.getErrorType())
                    .extensions(graphQLError.getExtensions())
                    .path(error.getPath())
                    .locations(error.getLocations())
                    .build();
        }
        GraphQLExecutionConfiguration.ErrorsConfiguration errors = configuration.getErrors();
        if (exception.getMessage() != null
                && matches(exception, errors.getShowMessagesFor())
                && !matches(exception, errors.getHideMessagesFor())) {
            return GraphqlErrorBuilder.newError()
                    .message(exception.getMessage())
                    .errorType(graphql.ErrorType.DataFetchingException)
                    .path(error.getPath())
                    .locations(error.getLocations())
                    .build();
        }
        LOG.error("Exception while fetching data ({}): {}", error.getPath(), exception.getMessage(), exception);
        return GraphqlErrorBuilder.newError()
                .message(errors.getDefaultMessage())
                .errorType(GraphQLErrorType.INTERNAL_ERROR)
                .path(error.getPath())
                .locations(error.getLocations())
                .build();
    }

    private static boolean matches(Throwable exception, List<String> classNames) {
        if (classNames.isEmpty()) {
            return false;
        }
        for (Class<?> type = exception.getClass(); type != null; type = type.getSuperclass()) {
            if (classNames.contains(type.getName())) {
                return true;
            }
        }
        return false;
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
        Duration timeout = configuration.getTimeout();
        if (timeout == null) {
            return null;
        }
        TimeoutSweeper sweeper = timeoutSweeper();
        if (sweeper == null) {
            executionInput.cancel();
            result.complete(notExecuted(GraphQLErrorType.TIMEOUT, TimeoutSweeper.SHUTDOWN_MESSAGE));
            return null;
        }
        return sweeper.register(result, executionInput, timeout);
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
                    sweeper = new TimeoutSweeper();
                    timeoutSweeper = sweeper;
                }
            }
        }
        return sweeper;
    }

    /**
     * Stops the sweeper that times out operations, with the application context. Operations
     * still running are completed with an error classified {@link GraphQLErrorType#TIMEOUT} and
     * cancelled, which releases their data loader registries.
     */
    @PreDestroy
    void closeTimeoutSweeper() {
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
     * @param registry the registry bean of an operation, if any
     * @param release  what releases it when the operation ends
     */
    private record OperationRegistry(@Nullable DataLoaderRegistry registry, Runnable release) {
        static final OperationRegistry NONE = new OperationRegistry(null, NOTHING);
    }
}
