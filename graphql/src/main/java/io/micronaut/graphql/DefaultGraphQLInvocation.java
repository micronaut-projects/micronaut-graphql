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
package io.micronaut.graphql;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.language.OperationDefinition;
import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanProvider;
import org.jspecify.annotations.Nullable;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpResponse;
import jakarta.inject.Singleton;
import org.dataloader.DataLoaderRegistry;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.Map;
import java.util.Set;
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

    private final BeanContext beanContext;
    private final GraphQLExecutionInputCustomizer graphQLExecutionInputCustomizer;
    private final @Nullable BeanProvider<DataLoaderRegistry> dataLoaderRegistry;

    /**
     * Default constructor.
     *
     * @param beanContext                     the bean context used to resolve the current {@link GraphQL} bean
     * @param graphQLExecutionInputCustomizer the {@link GraphQLExecutionInputCustomizer} instance
     * @param dataLoaderRegistry              the {@link DataLoaderRegistry} instance
     */
    public DefaultGraphQLInvocation(
            BeanContext beanContext,
            GraphQLExecutionInputCustomizer graphQLExecutionInputCustomizer,
            @Nullable BeanProvider<DataLoaderRegistry> dataLoaderRegistry) {
        this.beanContext = beanContext;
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
        Set<OperationDefinition.Operation> allowedOperations = invocationData.getAllowedOperations();
        boolean restricted = allowedOperations.size() < OperationDefinition.Operation.values().length;
        if (restricted) {
            // enforced on the operation GraphQL Java executes, see OperationTypeInstrumentation
            executionInputBuilder.graphQLContext(Map.of(OperationTypeInstrumentation.ALLOWED_OPERATIONS_KEY, allowedOperations));
        }
        ExecutionInput executionInput = executionInputBuilder.build();
        return Flux
                .from(graphQLExecutionInputCustomizer.customize(executionInput, httpRequest, httpResponse))
                .flatMap(customizedExecutionInput -> Mono.fromFuture(() -> {
                    try {
                        if (restricted) {
                            // a customizer may return an input with a context of its own, which
                            // would otherwise lift the restriction
                            customizedExecutionInput.getGraphQLContext().put(OperationTypeInstrumentation.ALLOWED_OPERATIONS_KEY, allowedOperations);
                        }
                        return resolveGraphQL().executeAsync(customizedExecutionInput);
                    } catch (Throwable e) {
                        CompletableFuture<ExecutionResult> future = new CompletableFuture<>();
                        future.completeExceptionally(e);
                        return future;
                    }
                }));
    }

    private GraphQL resolveGraphQL() {
        return beanContext.findProxyTargetBeanDefinition(GraphQL.class, null).isPresent()
                ? beanContext.getProxyTargetBean(GraphQL.class, null)
                : beanContext.getBean(GraphQL.class);
    }
}
