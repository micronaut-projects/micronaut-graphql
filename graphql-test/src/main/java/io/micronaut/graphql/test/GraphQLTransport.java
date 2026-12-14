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

import java.security.Principal;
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
     * Runs a query or a mutation as a user, with headers. A transport that cannot run a request as
     * a user, such as one that sends it over HTTP, where the user is whoever the credentials it
     * sends authenticate, fails the request, which is what this method does unless a transport
     * implements it.
     *
     * @param request the request
     * @param headers the request headers to send
     * @param user    the user to run the request as
     * @return the response, as the specification defines it
     * @since 6.0.0
     */
    default CompletionStage<Map<String, Object>> execute(GraphQLRequest request, Map<String, String> headers, Principal user) {
        throw cannotRunAsUser(this);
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

    /**
     * Runs a subscription as a user, with headers. A transport that cannot run a request as a user
     * fails the subscription, which is what this method does unless a transport implements it.
     *
     * @param request the request
     * @param headers the request headers to send
     * @param user    the user to run the subscription as
     * @return each response, as the specification defines it
     * @since 6.0.0
     */
    default Publisher<Map<String, Object>> executeSubscription(GraphQLRequest request, Map<String, String> headers, Principal user) {
        return Flux.error(cannotRunAsUser(this));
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
     * Runs an operation that may defer fragments with {@code @defer} with headers. A transport
     * that cannot send headers fails the operation, rather than running it without them, which is
     * what this method does unless a transport implements it.
     *
     * @param request the request
     * @param headers the request headers to send
     * @return the initial result, then each incremental payload
     * @since 6.0.0
     */
    default Publisher<Map<String, Object>> executeIncremental(GraphQLRequest request, Map<String, String> headers) {
        if (!headers.isEmpty()) {
            return Flux.error(cannotSendHeaders(this, headers));
        }
        return executeIncremental(request);
    }

    /**
     * Runs an operation that may defer fragments with {@code @defer} as a user, with headers. A
     * transport that cannot run a request as a user fails the operation, which is what this method
     * does unless a transport implements it.
     *
     * @param request the request
     * @param headers the request headers to send
     * @param user    the user to run the operation as
     * @return the initial result, then each incremental payload
     * @since 6.0.0
     */
    default Publisher<Map<String, Object>> executeIncremental(GraphQLRequest request, Map<String, String> headers, Principal user) {
        return Flux.error(cannotRunAsUser(this));
    }

    private static UnsupportedOperationException cannotRunAsUser(GraphQLTransport transport) {
        return new UnsupportedOperationException("The transport " + transport.getClass().getName()
            + " cannot run a request as a user: send the credentials of the user, such as an Authorization header, with header(name, value)");
    }

    private static UnsupportedOperationException cannotSendHeaders(GraphQLTransport transport, Map<String, String> headers) {
        return new UnsupportedOperationException("The transport " + transport.getClass().getName()
            + " cannot send headers, so the request is not sent without " + headers.keySet());
    }
}
