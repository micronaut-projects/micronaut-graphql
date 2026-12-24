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
package io.micronaut.graphql.client.transport;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.websocket.CloseReason;
import io.micronaut.websocket.WebSocketClient;
import io.micronaut.websocket.WebSocketSession;
import io.micronaut.websocket.annotation.ClientWebSocket;
import io.micronaut.websocket.annotation.OnClose;
import io.micronaut.websocket.annotation.OnMessage;
import io.micronaut.websocket.annotation.OnOpen;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.CompletableFuture;

/**
 * The client end of a {@code graphql-transport-ws} connection, which passes the messages of the
 * service to the listener of the subscription that opened it.
 *
 * @since 6.0.0
 */
@Internal
@ClientWebSocket(subprotocol = WebSocketGraphQLClientTransport.PROTOCOL)
@Requires(classes = WebSocketClient.class)
@SuppressWarnings("java:S3077") // volatile publishes the references; what they refer to is safe to share, or has its own lock
public abstract class GraphQLWsClientEndpoint implements AutoCloseable {

    /**
     * The largest message that is read: a response of a subscription can be large.
     */
    static final int MAX_PAYLOAD_LENGTH = 16 * 1024 * 1024;

    private volatile @Nullable WebSocketSession session;
    private volatile @Nullable Listener listener;

    /**
     * @param session the session that opens
     */
    @OnOpen
    public void onOpen(WebSocketSession session) {
        this.session = session;
    }

    /**
     * @param message a message of the service
     */
    @OnMessage(maxPayloadLength = MAX_PAYLOAD_LENGTH)
    public void onMessage(String message) {
        Listener current = listener;
        if (current != null) {
            current.onMessage(message);
        }
    }

    /**
     * @param reason why the connection closes
     */
    @OnClose
    public void onClose(CloseReason reason) {
        Listener current = listener;
        if (current != null) {
            current.onClose(reason);
        }
    }

    /**
     * @param listener receives the messages of the connection
     */
    void listen(Listener listener) {
        this.listener = listener;
    }

    /**
     * @param message a message
     * @return a stage that completes when the message is sent
     */
    CompletableFuture<String> send(String message) {
        WebSocketSession current = session;
        if (current == null || !current.isOpen()) {
            return CompletableFuture.failedFuture(new IllegalStateException("The WebSocket connection is closed"));
        }
        try {
            return current.sendAsync(message);
        } catch (RuntimeException | Error e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /**
     * Closes the connection.
     *
     * @param reason the reason
     */
    void close(CloseReason reason) {
        WebSocketSession current = session;
        if (current != null && current.isOpen()) {
            current.close(reason);
        }
    }

    @Override
    public abstract void close();

    /**
     * Receives the messages of a connection.
     */
    interface Listener {

        /**
         * @param message a message
         */
        void onMessage(String message);

        /**
         * @param reason why the connection closed
         */
        void onClose(CloseReason reason);
    }
}
