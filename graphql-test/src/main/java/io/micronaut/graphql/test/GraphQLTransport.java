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
import reactor.core.publisher.Flux;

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
     * Runs a query or a mutation with headers. A transport that cannot send headers fails the
     * request, rather than sending it without them, which is what this method does unless a
     * transport implements it.
     *
     * @param request the request
     * @param headers the request headers to send
     * @return the response, as the specification defines it
     * @since 6.0.0
     */
    default CompletionStage<Map<String, Object>> execute(GraphQLRequest request, Map<String, String> headers) {
        if (!headers.isEmpty()) {
            throw cannotSendHeaders(this, headers);
        }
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
     * Runs a subscription with headers. A transport that cannot send headers fails the
     * subscription, rather than starting it without them, which is what this method does unless a
     * transport implements it.
     *
     * @param request the request
     * @param headers the request headers to send
     * @return each response, as the specification defines it
     * @since 6.0.0
     */
    default Publisher<Map<String, Object>> executeSubscription(GraphQLRequest request, Map<String, String> headers) {
        if (!headers.isEmpty()) {
            return Flux.error(cannotSendHeaders(this, headers));
        }
        return executeSubscription(request);
    }

    private static UnsupportedOperationException cannotSendHeaders(GraphQLTransport transport, Map<String, String> headers) {
        return new UnsupportedOperationException("The transport " + transport.getClass().getName()
            + " cannot send headers, so the request is not sent without " + headers.keySet());
    }
}
