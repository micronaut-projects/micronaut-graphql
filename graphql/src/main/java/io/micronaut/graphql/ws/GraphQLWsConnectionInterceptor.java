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

import graphql.GraphQLContext;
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
 * <p>An interceptor keeps what it learns of the client in the context of the connection that it
 * is given: its entries are in the {@link GraphQLContext} of every operation of the connection, and
 * of no other connection. The user that it authenticates goes there under
 * {@link #PRINCIPAL_CONTEXT_KEY}, and is then the user of the operations of the connection. It
 * should not keep it in the {@link WebSocketSession}: with Micronaut Session, the attributes of the
 * session are those of the HTTP session, which every connection of the same HTTP session shares, so
 * another connection would see them. The payload of the {@code connection_init} message and the
 * session are in the {@code GraphQLContext} of every operation too, under
 * {@link #CONNECTION_INIT_PAYLOAD_CONTEXT_KEY} and {@link #SESSION_CONTEXT_KEY}.</p>
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@FunctionalInterface
public interface GraphQLWsConnectionInterceptor extends Ordered {

    /**
     * The key of the {@link WebSocketSession} of the connection in the {@link GraphQLContext}
     * of each of its operations.
     */
    String SESSION_CONTEXT_KEY = "micronaut.graphql.ws.session";

    /**
     * The key of the payload of the {@code connection_init} message in the
     * {@link GraphQLContext} of each operation of the connection. The payload is an empty
     * map when the client sent none.
     */
    String CONNECTION_INIT_PAYLOAD_CONTEXT_KEY = "micronaut.graphql.ws.connection-init-payload";

    /**
     * The key of the user of the connection, a {@link java.security.Principal} such as the
     * {@code Authentication} of Micronaut Security, that an interceptor authenticated and put into
     * the context of the connection. It takes the place of the user of the HTTP request that
     * opened the connection: access annotations are checked against the roles of the
     * {@code Authentication}, and a resolver method's {@code Authentication} or {@code Principal}
     * parameter takes it. Without one, the user is that of the HTTP request.
     */
    String PRINCIPAL_CONTEXT_KEY = "micronaut.graphql.ws.principal";

    /**
     * Called when a client initialises its connection, in the propagated context of the request that
     * opened the connection.
     *
     * @param payload the payload of the {@code connection_init} message, empty if there is none
     * @param session the WebSocket session of the connection
     * @param context the context of the connection, empty for the first interceptor: the entries it
     *                has when an operation of the connection starts are in the
     *                {@link GraphQLContext} of the operation
     * @return a publisher of entries for the payload of the {@code connection_ack} message, which
     * may complete empty; an error rejects the connection, which is closed with {@code 4403}, or,
     * for an {@link io.micronaut.http.exceptions.HttpStatusException}, with {@code 4000} plus its
     * status if that is a {@code 4xx} status, such as {@code 4401} for {@code 401 Unauthorized},
     * and {@code 4500} otherwise, with its message as the reason
     */
    Publisher<Map<String, Object>> onConnectionInit(Map<String, Object> payload, WebSocketSession session, GraphQLContext context);
}
