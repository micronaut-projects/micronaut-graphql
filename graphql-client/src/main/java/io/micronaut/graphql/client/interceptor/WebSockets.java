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
package io.micronaut.graphql.client.interceptor;

import io.micronaut.context.BeanProvider;
import io.micronaut.graphql.client.GraphQLClientConfiguration;
import io.micronaut.graphql.client.GraphQLWsConnectionParams;
import io.micronaut.graphql.client.transport.GraphQLClientRequest;
import io.micronaut.graphql.client.transport.WebSocketGraphQLClientTransport;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import io.micronaut.websocket.WebSocketClient;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Mono;

import java.util.function.Consumer;

/**
 * The WebSocket transport, in a class of its own, which is only loaded when the WebSocket client
 * is on the classpath.
 *
 * @since 6.0.0
 */
final class WebSockets {

    private WebSockets() {
    }

    static @Nullable Object transport(HttpClient client, String clientId, String path, JsonMapper jsonMapper,
                                      GraphQLClientConfiguration configuration,
                                      BeanProvider<GraphQLWsConnectionParams> connectionParams) {
        if (!(client instanceof WebSocketClient webSocketClient)) {
            return null;
        }
        return new WebSocketGraphQLClientTransport(
            webSocketClient,
            path,
            jsonMapper,
            configuration.getConnectionAckTimeout(),
            () -> connectionParams.isPresent() ? connectionParams.get().connectionParams(clientId) : Mono.empty(),
            configuration.getWebSocketKeepAlive(),
            configuration.getWebSocketReconnectAttempts(),
            configuration.getWebSocketReconnectDelay()
        );
    }

    static Publisher<JsonNode> subscribe(Object transport, GraphQLClientRequest request,
                                         Consumer<MutableHttpRequest<?>> customize) {
        return ((WebSocketGraphQLClientTransport) transport).executeSubscription(request, customize);
    }

    static void close(Object transport) {
        ((WebSocketGraphQLClientTransport) transport).close();
    }
}
