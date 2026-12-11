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
import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import graphql.parser.ParserOptions;
import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanProvider;
import io.micronaut.core.order.OrderUtil;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.context.ServerRequestContext;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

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

    private final BeanContext beanContext;
    private final List<GraphQLInterceptor> interceptors;
    private final List<GraphQLExceptionResolver> exceptionResolvers;
    private final GraphQLExecutionInputCustomizer executionInputCustomizer;
    private final @Nullable BeanProvider<DataLoaderRegistry> dataLoaderRegistry;
    private final GraphQLExecutionConfiguration configuration;
    private final @Nullable ParserOptions parserOptions;
    private volatile @Nullable GraphQL graphQL;
    private volatile @Nullable Boolean refreshable;

    /**
     * Default constructor.
     *
     * @param beanContext              the bean context the {@link GraphQL} bean is resolved from
     * @param interceptors             the interceptors
     * @param exceptionResolvers       the exception resolvers
     * @param executionInputCustomizer the legacy execution input customizer
     * @param dataLoaderRegistry       the data loader registry, if any
     * @param configuration            the execution configuration
     */
    public DefaultGraphQLExecutor(BeanContext beanContext,
                                  List<GraphQLInterceptor> interceptors,
                                  List<GraphQLExceptionResolver> exceptionResolvers,
                                  GraphQLExecutionInputCustomizer executionInputCustomizer,
                                  @Nullable BeanProvider<DataLoaderRegistry> dataLoaderRegistry,
                                  GraphQLExecutionConfiguration configuration) {
        this.beanContext = beanContext;
        this.interceptors = sorted(interceptors);
        this.exceptionResolvers = sorted(exceptionResolvers);
        this.executionInputCustomizer = executionInputCustomizer;
        this.dataLoaderRegistry = dataLoaderRegistry;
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
        return proceed(0, request);
    }

    private CompletionStage<ExecutionResult> proceed(int index, GraphQLRequest request) {
        if (index == interceptors.size()) {
            return executeRequest(request);
        }
        try {
            return interceptors.get(index).intercept(request, next -> proceed(index + 1, next));
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private CompletionStage<ExecutionResult> executeRequest(GraphQLRequest request) {
        ExecutionInput executionInput;
        try {
            executionInput = executionInput(request);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        if (executionInputCustomizer instanceof DefaultGraphQLExecutionInputCustomizer) {
            return execute(executionInput, request);
        }
        @SuppressWarnings("unchecked")
        MutableHttpResponse<String> httpResponse = (MutableHttpResponse<String>) request.getHttpResponse();
        HttpRequest<?> httpRequest = request.getHttpRequest();
        return Mono.from(executionInputCustomizer.customize(executionInput, httpRequest, httpResponse))
                // a customizer may read the originating request from the Reactor context
                .contextWrite(context -> httpRequest == null ? context : context.put(ServerRequestContext.KEY, httpRequest))
                .toFuture()
                .thenCompose(customized -> execute(customized == null ? executionInput : customized, request));
    }

    private ExecutionInput executionInput(GraphQLRequest request) {
        ExecutionInput.Builder builder = ExecutionInput.newExecutionInput()
                .query(request.getDocument())
                .operationName(request.getOperationName())
                .variables(request.getVariables())
                .extensions(request.getExtensions());
        if (request.getLocale() != null) {
            builder.locale(request.getLocale());
        }
        if (dataLoaderRegistry != null) {
            builder.dataLoaderRegistry(dataLoaderRegistry.get());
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
        ExecutionInput executionInput = builder.build();
        enforceLimits(executionInput, request);
        return executionInput;
    }

    /**
     * Puts the request's restrictions into the context of the input that is executed. They are
     * applied last, so that neither a configurer nor a customizer that gives the input a context
     * of its own can lift them.
     */
    private void enforceLimits(ExecutionInput executionInput, GraphQLRequest request) {
        if (request.getAllowedOperations().size() < graphql.language.OperationDefinition.Operation.values().length) {
            // enforced on the operation GraphQL Java executes, see OperationTypeInstrumentation
            executionInput.getGraphQLContext().put(OperationTypeInstrumentation.ALLOWED_OPERATIONS_KEY, request.getAllowedOperations());
        }
        if (parserOptions != null) {
            executionInput.getGraphQLContext().put(ParserOptions.class, parserOptions);
        }
    }

    private CompletableFuture<ExecutionResult> execute(ExecutionInput executionInput, GraphQLRequest request) {
        CompletableFuture<ExecutionResult> execution;
        try {
            enforceLimits(executionInput, request);
            execution = graphQL().executeAsync(executionInput);
        } catch (RuntimeException e) {
            execution = CompletableFuture.failedFuture(e);
        }
        Duration timeout = configuration.getTimeout();
        if (timeout != null) {
            execution = execution.orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS);
        }
        CompletableFuture<ExecutionResult> result = execution
                .handle((executionResult, e) -> {
                    if (e != null) {
                        return failed(executionInput, unwrap(e));
                    }
                    return mapErrors(executionResult);
                });
        // cancelling the result, for example because the client went away, cancels the execution
        result.whenComplete((r, e) -> {
            if (e instanceof CancellationException) {
                executionInput.cancel();
            }
        });
        return result;
    }

    private ExecutionResult failed(ExecutionInput executionInput, Throwable e) {
        if (e instanceof TimeoutException) {
            executionInput.cancel();
            return ExecutionResult.newExecutionResult()
                    .addError(GraphqlErrorBuilder.newError()
                            .message("The operation did not complete within " + configuration.getTimeout())
                            .errorType(GraphQLErrorType.TIMEOUT)
                            .build())
                    .build();
        }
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
        if (resolved == null) {
            resolved = beanContext.getBean(GraphQL.class);
            graphQL = resolved;
        }
        return resolved;
    }

    private static <T> List<T> sorted(List<T> beans) {
        List<T> sorted = new ArrayList<>(beans);
        OrderUtil.sort(sorted);
        return List.copyOf(sorted);
    }
}
