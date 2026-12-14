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
package io.micronaut.graphql.test;

import io.micronaut.graphql.GraphQLRequest;
import org.reactivestreams.Publisher;

import java.util.Map;
import java.util.concurrent.CompletionStage;

/**
 * Sends the requests of a {@link GraphQLTester}.
 *
 * @since 6.0.0
 */
public interface GraphQLTransport {

    /**
     * Runs a query or a mutation.
     *
     * @param request the request
     * @return the response, as the specification defines it
     */
    CompletionStage<Map<String, Object>> execute(GraphQLRequest request);

    /**
     * Runs a query or a mutation with additional transport headers.
     *
     * @param request the request
     * @param headers the request headers to send
     * @return the response, as the specification defines it
     * @since 6.0.0
     */
    default CompletionStage<Map<String, Object>> execute(GraphQLRequest request, Map<String, String> headers) {
        return execute(request);
    }

    /**
     * Runs a subscription.
     *
     * @param request the request
     * @return each response, as the specification defines it
     */
    Publisher<Map<String, Object>> executeSubscription(GraphQLRequest request);

    /**
     * Runs a subscription with additional transport headers.
     *
     * @param request the request
     * @param headers the request headers to send
     * @return each response, as the specification defines it
     * @since 6.0.0
     */
    default Publisher<Map<String, Object>> executeSubscription(GraphQLRequest request, Map<String, String> headers) {
        return executeSubscription(request);
    }

    /**
     * Runs an operation that may defer fragments with {@code @defer}, which needs
     * {@code graphql.execution.incremental.enabled}. By default, it runs as a subscription does,
     * since a transport that streams the events of a subscription streams incremental payloads too.
     *
     * @param request the request, which {@linkplain GraphQLRequest#isIncrementalDelivery() can deliver incremental results}
     * @return the initial result, then each incremental payload, as the specification defines them
     * @since 6.0.0
     */
    default Publisher<Map<String, Object>> executeIncremental(GraphQLRequest request) {
        return executeSubscription(request);
    }

    /**
     * Runs an operation that may defer fragments with {@code @defer} with additional transport headers.
     * By default, it runs as {@link #executeIncremental(GraphQLRequest)} does, without the headers,
     * as the other methods with headers do: a transport that sends headers overrides it.
     *
     * @param request the request
     * @param headers the request headers to send
     * @return the initial result, then each incremental payload
     * @since 6.0.0
     */
    default Publisher<Map<String, Object>> executeIncremental(GraphQLRequest request, Map<String, String> headers) {
        return executeIncremental(request);
    }
}
