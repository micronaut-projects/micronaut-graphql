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
 * Gives the payload of the {@code connection_init} message of the {@code graphql-transport-ws}
 * connections of the GraphQL clients, such as a token that the service authenticates the
 * connection with. A bean of this type is called for each subscription, in its context, and again
 * each time the subscription is reconnected after its connection dropped; the
 * subscriptions share a connection only when their payloads, and the headers that open the
 * connection, are the same. Without one, the payload is empty.
 *
 * @since 6.0.0
 */
@FunctionalInterface
public interface GraphQLWsConnectionParams {

    /**
     * @param clientId the id of the {@link io.micronaut.graphql.client.annotation.GraphQLClient}
     *                 that connects: its URL or service id
     * @return the payload, as one map
     */
    Publisher<Map<String, Object>> connectionParams(String clientId);
}
