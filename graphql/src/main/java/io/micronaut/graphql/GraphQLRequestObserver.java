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
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.order.Ordered;
import org.jspecify.annotations.Nullable;

/**
 * Observes each request that the {@link DefaultGraphQLExecutor} executes, from when it receives
 * the request, before the {@link GraphQLInterceptor}s, until its result completes in any way:
 * with a result, an error, a timeout, or because it was cancelled. A request that is refused
 * before GraphQL Java executes it, or whose execution never completes, is observed too.
 *
 * @since 6.0.0
 */
@Internal
public interface GraphQLRequestObserver extends Ordered {

    /**
     * Begins the observation of a request. The executor puts the observation into the
     * {@link graphql.GraphQLContext} of its execution, under the class of the observation, so
     * that instrumentations can find it.
     *
     * @param request the request, as the executor received it
     * @return the observation of the request
     */
    Observation observe(GraphQLRequest request);

    /**
     * The observation of one request.
     */
    interface Observation {

        /**
         * Ends the observation, once, when the result of the request completes.
         *
         * @param outcome how the request ended
         * @param result  the result, if the request completed with one
         * @param error   the error, if it failed or was cancelled
         */
        void complete(GraphQLRequestOutcome outcome, @Nullable ExecutionResult result, @Nullable Throwable error);
    }
}
