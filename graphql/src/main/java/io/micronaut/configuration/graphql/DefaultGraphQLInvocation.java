/*
 * Copyright 2017-2020 original authors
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
package io.micronaut.configuration.graphql;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.language.Document;
import graphql.parser.InvalidSyntaxException;
import io.micronaut.aop.InterceptedProxy;
import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanProvider;
import jakarta.inject.Inject;
import org.jspecify.annotations.Nullable;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpResponse;
import jakarta.inject.Singleton;
import org.dataloader.DataLoaderRegistry;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * The default implementation for invoking GraphQL requests.
 *
 * @author Marcel Overdijk
 * @author Graeme Rocher
 * @author James Kleeh
 * @since 1.0
 * @see GraphQLExecutionInputCustomizer#customize(ExecutionInput, HttpRequest, MutableHttpResponse)
 * @see GraphQL#executeAsync(ExecutionInput.Builder)
 */
@Singleton
public class DefaultGraphQLInvocation implements GraphQLInvocation {

    private final @Nullable BeanContext beanContext;
    private final @Nullable GraphQL graphQL;
    private final GraphQLExecutionInputCustomizer graphQLExecutionInputCustomizer;
    private final @Nullable BeanProvider<DataLoaderRegistry> dataLoaderRegistry;

    /**
     * Default constructor.
     *
     * @param beanContext                     the bean context used to resolve the current {@link GraphQL} bean
     * @param graphQLExecutionInputCustomizer the {@link GraphQLExecutionInputCustomizer} instance
     * @param dataLoaderRegistry              the {@link DataLoaderRegistry} instance
     */
    @Inject
    public DefaultGraphQLInvocation(
            BeanContext beanContext,
            GraphQLExecutionInputCustomizer graphQLExecutionInputCustomizer,
            @Nullable BeanProvider<DataLoaderRegistry> dataLoaderRegistry) {
        this.beanContext = beanContext;
        this.graphQL = null;
        this.graphQLExecutionInputCustomizer = graphQLExecutionInputCustomizer;
        this.dataLoaderRegistry = dataLoaderRegistry;
    }

    /**
     * Compatibility constructor for direct instantiation.
     *
     * @param graphQL                         the {@link GraphQL} instance
     * @param graphQLExecutionInputCustomizer the {@link GraphQLExecutionInputCustomizer} instance
     * @param dataLoaderRegistry              the {@link DataLoaderRegistry} instance
     * @deprecated Use {@link #DefaultGraphQLInvocation(BeanContext, GraphQLExecutionInputCustomizer, BeanProvider)} instead.
     */
    @Deprecated(forRemoval = true, since = "5.1.0")
    public DefaultGraphQLInvocation(
            GraphQL graphQL,
            GraphQLExecutionInputCustomizer graphQLExecutionInputCustomizer,
            @Nullable BeanProvider<DataLoaderRegistry> dataLoaderRegistry) {
        this.beanContext = null;
        this.graphQL = graphQL;
        this.graphQLExecutionInputCustomizer = graphQLExecutionInputCustomizer;
        this.dataLoaderRegistry = dataLoaderRegistry;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Publisher<ExecutionResult> invoke(
            GraphQLInvocationData invocationData,
            HttpRequest httpRequest,
            @Nullable MutableHttpResponse<String> httpResponse) {
        ExecutionInput.Builder executionInputBuilder = ExecutionInput.newExecutionInput()
                .query(invocationData.getQuery())
                .operationName(invocationData.getOperationName())
                .variables(invocationData.getVariables());
        if (dataLoaderRegistry != null) {
            executionInputBuilder.dataLoaderRegistry(dataLoaderRegistry.get());
        }
        ExecutionInput executionInput = executionInputBuilder.build();
        return Flux
                .from(graphQLExecutionInputCustomizer.customize(executionInput, httpRequest, httpResponse))
                .flatMap(customizedExecutionInput -> {
                    if (invocationData.isQueryOnly()) {
                        Mono<ExecutionResult> rejected = checkQueryOnly(invocationData, customizedExecutionInput);
                        if (rejected != null) {
                            return rejected;
                        }
                    }
                    return execute(customizedExecutionInput);
                });
    }

    /**
     * Checks that a customized execution input still executes a query only. A
     * {@link GraphQLExecutionInputCustomizer} can replace the query, for example with a persisted
     * query, so the document checked before the customizer ran is not always the one executed.
     *
     * <p>The check is skipped only when {@link GraphQLController} already checked this query and
     * operation name, and the customizer left both unchanged. Query-only data that was created
     * through the public constructor was not checked, so it is always parsed and checked.</p>
     *
     * @param invocationData the invocation data
     * @param executionInput the customized execution input
     * @return {@code null} if the input can be executed, otherwise the result to return instead
     */
    private static @Nullable Mono<ExecutionResult> checkQueryOnly(GraphQLInvocationData invocationData, ExecutionInput executionInput) {
        String query = executionInput.getQuery();
        String operationName = executionInput.getOperationName();
        if (invocationData.isQueryOnlyChecked()
                && Objects.equals(query, invocationData.getQuery())
                && Objects.equals(operationName, invocationData.getOperationName())) {
            // unchanged, and already checked by the controller
            return null;
        }
        Document document;
        try {
            document = GetOperations.parse(query);
        } catch (InvalidSyntaxException e) {
            // the document cannot be executed, so it is reported without being executed
            return Mono.just(ExecutionResult.newExecutionResult().addError(e.toInvalidSyntaxError()).build());
        }
        if (!GetOperations.isQueryOnly(document, operationName)) {
            return Mono.error(new GetOperations.NotAllowedException());
        }
        return null;
    }

    private Mono<ExecutionResult> execute(ExecutionInput customizedExecutionInput) {
        return Mono.fromFuture(() -> {
            try {
                return resolveGraphQL().executeAsync(customizedExecutionInput);
            } catch (Throwable e) {
                CompletableFuture<ExecutionResult> future = new CompletableFuture<>();
                future.completeExceptionally(e);
                return future;
            }
        });
    }

    private GraphQL resolveGraphQL() {
        if (beanContext != null) {
            return beanContext.findProxyTargetBeanDefinition(GraphQL.class, null).isPresent()
                    ? beanContext.getProxyTargetBean(GraphQL.class, null)
                    : beanContext.getBean(GraphQL.class);
        }
        GraphQL resolvedGraphQL = graphQL;
        if (resolvedGraphQL == null) {
            throw new IllegalStateException("GraphQL instance is not available");
        }
        if (resolvedGraphQL instanceof InterceptedProxy<?> interceptedProxy) {
            Object interceptedTarget = interceptedProxy.interceptedTarget();
            if (interceptedTarget instanceof GraphQL target) {
                return target;
            }
            throw new IllegalStateException("GraphQL proxy target is not available");
        }
        return resolvedGraphQL;
    }
}
