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
package io.micronaut.graphql.ws;

import io.micronaut.core.order.Ordered;
import io.micronaut.websocket.WebSocketSession;
import org.reactivestreams.Publisher;

import java.util.Map;

/**
 * Handles the {@code connection_init} message of a graphql-ws connection, for example to
 * authenticate the client from a token in its payload. Every bean is called, in order, before the
 * connection is acknowledged.
 *
 * <p>An interceptor rejects the connection by failing the publisher it returns. The connection is
 * then closed with {@code 4403 Forbidden}, as the protocol specifies. Until every interceptor has
 * completed, the connection is not acknowledged and reads no further message: a {@code subscribe}
 * message sent meanwhile waits, and runs once the connection is acknowledged, or not at all if it
 * is rejected. A {@code subscribe} message sent before {@code connection_init} closes the
 * connection with {@code 4401 Unauthorized}.</p>
 *
 * <p>An interceptor should not keep what it learns, such as the authenticated user, in the
 * {@link WebSocketSession}: with Micronaut Session, its attributes are those of the HTTP session,
 * which every connection of the same HTTP session shares, so another connection would see them.
 * The payload of the {@code connection_init} message, which identifies the client of this
 * connection, and the session are in the {@link graphql.GraphQLContext} of every operation of the
 * connection, under {@link #CONNECTION_INIT_PAYLOAD_CONTEXT_KEY} and {@link #SESSION_CONTEXT_KEY}:
 * a resolver resolves the user from the payload.</p>
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@FunctionalInterface
public interface GraphQLWsConnectionInterceptor extends Ordered {

    /**
     * The key of the {@link WebSocketSession} of the connection in the {@link graphql.GraphQLContext}
     * of each of its operations.
     */
    String SESSION_CONTEXT_KEY = "micronaut.graphql.ws.session";

    /**
     * The key of the payload of the {@code connection_init} message in the
     * {@link graphql.GraphQLContext} of each operation of the connection. The payload is an empty
     * map when the client sent none.
     */
    String CONNECTION_INIT_PAYLOAD_CONTEXT_KEY = "micronaut.graphql.ws.connection-init-payload";

    /**
     * Called when a client initialises its connection.
     *
     * @param payload the payload of the {@code connection_init} message, empty if there is none
     * @param session the WebSocket session of the connection
     * @return a publisher of entries for the payload of the {@code connection_ack} message, which
     * may complete empty; an error rejects the connection, which is closed with {@code 4403}, or,
     * for an {@link io.micronaut.http.exceptions.HttpStatusException}, with {@code 4000} plus its
     * status if that is a {@code 4xx} status, such as {@code 4401} for {@code 401 Unauthorized},
     * and {@code 4500} otherwise, with its message as the reason
     */
    Publisher<Map<String, Object>> onConnectionInit(Map<String, Object> payload, WebSocketSession session);
}
