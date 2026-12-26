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

import graphql.ExecutionResult;
import io.micronaut.core.order.Ordered;

import java.util.concurrent.CompletionStage;

/**
 * Intercepts every GraphQL request before it is executed, whatever its transport: HTTP, a
 * graphql-ws WebSocket, or a direct call to {@link GraphQLExecutor}. Interceptors are beans,
 * called in {@link Ordered order}. An interceptor can inspect or replace the request, add to its
 * {@link graphql.ExecutionInput}, short-circuit with its own result, or change the result.
 *
 * <pre>{@code
 * @Singleton
 * class TenantInterceptor implements GraphQLInterceptor {
 *     public CompletionStage<ExecutionResult> intercept(GraphQLRequest request, Chain chain) {
 *         String tenant = request.getHttpRequest().getHeaders().get("X-Tenant");
 *         request.configureExecutionInput(input -> input.graphQLContext(Map.of("tenant", tenant)));
 *         return chain.proceed(request);
 *     }
 * }
 * }</pre>
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@FunctionalInterface
public interface GraphQLInterceptor extends Ordered {

    /**
     * Intercepts a request.
     *
     * @param request the request
     * @param chain   the rest of the chain, ending with the execution
     * @return the result
     */
    CompletionStage<ExecutionResult> intercept(GraphQLRequest request, Chain chain);

    /**
     * The rest of an interceptor chain.
     */
    @FunctionalInterface
    interface Chain {

        /**
         * Passes the request to the next interceptor, or executes it. An interceptor may call this
         * on another thread, such as one that completes a value it waited for: the rest of the chain
         * still runs in the propagated context that the interceptor was called in, with the current
         * HTTP request. Elements that the interceptor adds to that context are kept.
         *
         * @param request the request
         * @return the result
         */
        CompletionStage<ExecutionResult> proceed(GraphQLRequest request);
    }
}
