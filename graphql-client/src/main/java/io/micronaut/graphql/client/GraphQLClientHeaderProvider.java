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
package io.micronaut.graphql.client;

import org.reactivestreams.Publisher;

import java.util.Map;

/**
 * Supplies HTTP headers for a {@link io.micronaut.graphql.client.annotation.GraphQLClient},
 * applied to both HTTP requests and WebSocket handshake requests. It is called for each request
 * and subscription, and again each time a subscription's WebSocket connection is reopened after
 * it dropped, so that a reconnection sends current headers, such as a refreshed token. Multiple beans can be
 * registered and ordered with {@link io.micronaut.core.annotation.Order} or
 * {@link io.micronaut.core.order.Ordered}.
 *
 * @since 6.0.0
 */
@FunctionalInterface
public interface GraphQLClientHeaderProvider {

    /**
     * Returns the headers to send for the given client id or URL.
     *
     * @param clientId the id of the {@link io.micronaut.graphql.client.annotation.GraphQLClient}:
     *                 its URL or service id
     * @return the headers, as a single map or empty publisher
     */
    Publisher<Map<String, String>> headers(String clientId);
}
