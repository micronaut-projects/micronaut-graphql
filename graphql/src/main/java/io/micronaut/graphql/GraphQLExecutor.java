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

import java.util.concurrent.CompletionStage;

/**
 * Executes GraphQL requests: runs the {@link GraphQLInterceptor}s, then executes the request
 * against the {@link graphql.GraphQL} bean, applying the configured timeout and error mapping.
 * The HTTP endpoint and the graphql-ws handler both execute through it.
 *
 * <p>For a subscription the result's data is a {@link org.reactivestreams.Publisher} of
 * {@link ExecutionResult}, one per event.</p>
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
public interface GraphQLExecutor {

    /**
     * Executes a request.
     *
     * @param request the request
     * @return the result; cancelling it cancels the execution
     */
    CompletionStage<ExecutionResult> execute(GraphQLRequest request);
}
