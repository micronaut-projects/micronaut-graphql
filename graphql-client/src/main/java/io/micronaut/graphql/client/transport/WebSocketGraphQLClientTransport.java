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

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.client.GraphQLClientConfiguration;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import io.micronaut.websocket.CloseReason;
import io.micronaut.websocket.WebSocketClient;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Runs subscriptions over a shared, multiplexed WebSocket connection with the
 * {@code graphql-transport-ws} protocol of
 * <a href="https://github.com/enisdenjo/graphql-ws/blob/master/PROTOCOL.md">graphql-ws</a>:
 * the client sends {@code connection_init}, waits for {@code connection_ack}, subscribes each
 * operation with a unique id, and routes {@code next}, {@code error}, and {@code complete}
 * frames by operation id.
 *
 * <p>Supports optional client-initiated {@code ping}/{@code pong} keep-alive and automatic
 * reconnect with re-subscription of active operations on unexpected connection drops.</p>
 *
 * @since 6.0.0
 */
@Internal
public final class WebSocketGraphQLClientTransport implements AutoCloseable {

    /**
     * The WebSocket subprotocol.
     */
    public static final String PROTOCOL = "graphql-transport-ws";

    private static final Argument<JsonNode> MESSAGE = Argument.of(JsonNode.class);

    private final WebSocketClient client;
    private final String path;
    private final JsonMapper jsonMapper;
    private final Duration ackTimeout;
    private final Supplier<Publisher<Map<String, Object>>> connectionParams;
    private final @Nullable Duration keepAlive;
    private final int reconnectAttempts;
    private final Duration reconnectDelay;
    private final AtomicLong operationIds = new AtomicLong(1);
    // the subscriptions of all the connections, by their ids, which are unique to this transport
    private final ConcurrentHashMap<String, ActiveSubscription> operations = new ConcurrentHashMap<>();
    private final Object connectionLock = new Object();
    // a connection is only shared by subscriptions that open it the same way, with the same
    // headers and connection_init payload, so that no subscription runs as another caller
    private final Map<ConnectionKey, SessionConnection> connections = new HashMap<>();
    private volatile boolean closed;

    /**
     * @param client           the WebSocket client
     * @param path             the path of the WebSocket endpoint, such as {@code /graphql-ws}
     * @param jsonMapper       writes and reads the messages
     * @param ackTimeout       how long to wait for {@code connection_ack}
     * @param connectionParams gives the payload of {@code connection_init} for each subscription
     */
    public WebSocketGraphQLClientTransport(WebSocketClient client, String path, JsonMapper jsonMapper, Duration ackTimeout,
                                           Supplier<Publisher<Map<String, Object>>> connectionParams) {
        this(client, path, jsonMapper, ackTimeout, connectionParams, null, 0,
            GraphQLClientConfiguration.DEFAULT_WEBSOCKET_RECONNECT_DELAY);
    }

    /**
     * @param client            the WebSocket client
     * @param path              the path of the WebSocket endpoint, such as {@code /graphql-ws}
     * @param jsonMapper        writes and reads the messages
     * @param ackTimeout        how long to wait for {@code connection_ack}
     * @param connectionParams  gives the payload of {@code connection_init} for each subscription
     * @param keepAlive         client ping interval, or null / zero to disable
     * @param reconnectAttempts max reconnect attempts after unexpected disconnect
     * @param reconnectDelay    delay before attempting reconnect
     */
    public WebSocketGraphQLClientTransport(WebSocketClient client, String path, JsonMapper jsonMapper, Duration ackTimeout,
                                           Supplier<Publisher<Map<String, Object>>> connectionParams,
                                           @Nullable Duration keepAlive, int reconnectAttempts, Duration reconnectDelay) {
        this.client = client;
        this.path = path;
        this.jsonMapper = jsonMapper;
        this.ackTimeout = ackTimeout;
        this.connectionParams = connectionParams;
        this.keepAlive = keepAlive;
        this.reconnectAttempts = reconnectAttempts;
        this.reconnectDelay = reconnectDelay;
    }

    /**
     * Runs a subscription over a multiplexed WebSocket connection: one that was opened with the
     * same headers and {@code connection_init} payload, or else a new one.
     *
     * @param request the request
     * @param headers the headers of the HTTP request that opens the connection
     * @return the payload of each {@code next} message, a GraphQL response; an {@code error}
     * message is given as a response with its errors, which ends that subscription
     */
    public Flux<JsonNode> executeSubscription(GraphQLClientRequest request, Map<String, String> headers) {
        if (closed) {
            return Flux.error(new IllegalStateException("The GraphQL WebSocket transport has been closed"));
        }
        Map<String, String> connectionHeaders = Collections.unmodifiableMap(new LinkedHashMap<>(headers));
        // the payload is resolved for each subscription, in its context, and decides the
        // connection it may share
        return Mono.from(connectionParams.get())
            .defaultIfEmpty(Map.of())
            .flatMapMany(params -> {
                ConnectionKey key = new ConnectionKey(connectionHeaders, Collections.unmodifiableMap(new LinkedHashMap<>(params)));
                return Flux.<JsonNode>create(sink -> {
                    String opId = String.valueOf(operationIds.getAndIncrement());
                    ActiveSubscription subscription = new ActiveSubscription(opId, request, sink);
                    operations.put(opId, subscription);
                    sink.onDispose(() -> cancelOperation(opId));
                    attach(subscription, key);
                });
            });
    }

    @Override
    public void close() {
        closed = true;
        List<SessionConnection> toClose;
        synchronized (connectionLock) {
            toClose = new ArrayList<>(connections.values());
            connections.clear();
        }
        List<ActiveSubscription> remaining = new ArrayList<>();
        for (String key : new ArrayList<>(operations.keySet())) {
            ActiveSubscription removed = operations.remove(key);
            if (removed != null) {
                remaining.add(removed);
            }
        }
        for (ActiveSubscription sub : remaining) {
            if (sub.done.compareAndSet(false, true)) {
                sub.sink.error(new IllegalStateException("The GraphQL WebSocket client transport was closed"));
            }
        }
        for (SessionConnection connection : toClose) {
            connection.shutdown(CloseReason.NORMAL);
        }
    }

    private void attach(ActiveSubscription subscription, ConnectionKey key) {
        SessionConnection connection;
        boolean needNew = false;
        synchronized (connectionLock) {
            if (closed || subscription.done.get()) {
                operations.remove(subscription.id);
                if (subscription.done.compareAndSet(false, true)) {
                    subscription.sink.error(new IllegalStateException("The GraphQL WebSocket transport has been closed"));
                }
                return;
            }
            connection = connections.get(key);
            if (connection == null || connection.isClosed()) {
                connection = new SessionConnection(key, 0);
                connections.put(key, connection);
                needNew = true;
            }
            subscription.connection = connection;
            connection.operations.put(subscription.id, subscription);
        }
        if (needNew) {
            connection.connect();
        } else {
            connection.subscribe(subscription);
        }
    }

    private void cancelOperation(String opId) {
        ActiveSubscription subscription = operations.remove(opId);
        if (subscription == null) {
            return;
        }
        subscription.done.set(true);
        SessionConnection connection = subscription.connection;
        if (connection != null) {
            connection.operations.remove(opId);
            connection.sendComplete(subscription);
            maybeCloseIdleConnection(connection);
        }
    }

    private void completeOperation(SessionConnection connection, String opId) {
        ActiveSubscription subscription = connection.operations.remove(opId);
        if (subscription != null) {
            operations.remove(opId);
            if (subscription.done.compareAndSet(false, true)) {
                subscription.sink.complete();
            }
        }
        maybeCloseIdleConnection(connection);
    }

    private void deliverOperationError(SessionConnection connection, String opId, JsonNode errorResponse) {
        ActiveSubscription subscription = connection.operations.remove(opId);
        if (subscription != null) {
            operations.remove(opId);
            if (subscription.done.compareAndSet(false, true)) {
                subscription.sink.next(errorResponse);
                subscription.sink.complete();
            }
        }
        maybeCloseIdleConnection(connection);
    }

    private void failOperation(SessionConnection connection, ActiveSubscription subscription, Throwable error) {
        connection.operations.remove(subscription.id, subscription);
        operations.remove(subscription.id, subscription);
        if (subscription.done.compareAndSet(false, true)) {
            subscription.sink.error(error);
        }
        maybeCloseIdleConnection(connection);
    }

    private void maybeCloseIdleConnection(SessionConnection connection) {
        if (!connection.operations.isEmpty()) {
            return;
        }
        boolean close = false;
        synchronized (connectionLock) {
            if (connection.operations.isEmpty() && connections.get(connection.key) == connection) {
                connections.remove(connection.key);
                close = true;
            }
        }
        if (close) {
            connection.shutdown(CloseReason.NORMAL);
        }
    }

    private void onConnectionDropped(SessionConnection failedConnection, Throwable error, boolean reconnectable) {
        List<ActiveSubscription> toFail;
        SessionConnection replacement;
        List<ActiveSubscription> moved = new ArrayList<>();
        synchronized (connectionLock) {
            if (connections.get(failedConnection.key) == failedConnection) {
                connections.remove(failedConnection.key);
            }
            replacement = connections.get(failedConnection.key);
            if (!closed && reconnectable && replacement != null && !replacement.isClosed()) {
                // a subscription opened another connection the same way, once this one was closing
                for (ActiveSubscription subscription : failedConnection.operations.values()) {
                    subscription.connection = replacement;
                    replacement.operations.put(subscription.id, subscription);
                    moved.add(subscription);
                }
                failedConnection.operations.clear();
                toFail = List.of();
            } else if (!closed && reconnectable && !failedConnection.operations.isEmpty()
                    && failedConnection.reconnects < reconnectAttempts) {
                int attempt = failedConnection.reconnects + 1;
                SessionConnection reconnecting = new SessionConnection(failedConnection.key, attempt);
                // the subscriptions of the connection move to the new one, which subscribes them again
                for (ActiveSubscription subscription : failedConnection.operations.values()) {
                    subscription.connection = reconnecting;
                    reconnecting.operations.put(subscription.id, subscription);
                }
                failedConnection.operations.clear();
                connections.put(reconnecting.key, reconnecting);
                long delayMs = reconnectDelay.toMillis() * attempt;
                reconnecting.reconnectTask = Schedulers.parallel().schedule(() -> {
                    synchronized (connectionLock) {
                        if (closed || reconnecting.operations.isEmpty() || connections.get(reconnecting.key) != reconnecting) {
                            if (connections.get(reconnecting.key) == reconnecting) {
                                connections.remove(reconnecting.key);
                            }
                            return;
                        }
                    }
                    reconnecting.connect();
                }, delayMs, TimeUnit.MILLISECONDS);
                return;
            } else {
                toFail = new ArrayList<>(failedConnection.operations.values());
                failedConnection.operations.clear();
            }
        }
        if (replacement != null) {
            for (ActiveSubscription subscription : moved) {
                replacement.subscribe(subscription);
            }
        }
        for (ActiveSubscription sub : toFail) {
            operations.remove(sub.id);
            if (sub.done.compareAndSet(false, true)) {
                sub.sink.error(error);
            }
        }
    }

    /**
     * What opens a connection: the headers of its HTTP request and its {@code connection_init}
     * payload.
     *
     * @param headers the headers
     * @param params  the payload
     */
    private record ConnectionKey(Map<String, String> headers, Map<String, Object> params) {
    }

    private static final class ActiveSubscription {

        final String id;
        final GraphQLClientRequest request;
        final FluxSink<JsonNode> sink;
        final AtomicBoolean done = new AtomicBoolean();
        volatile @Nullable SessionConnection connection;
        // writes the subscribe and complete messages of the subscription one at a time, so that a
        // cancellation cannot complete it before the subscribe message that is being written
        final Object sendLock = new Object();
        // the connection the subscription was sent on, guarded by sendLock: it is sent once on
        // each connection, whether by the acknowledgement or by its registration, which can
        // happen at the same time. It goes with the subscription, so a connection keeps nothing of
        // the subscriptions that have ended
        @Nullable SessionConnection sentOn;

        ActiveSubscription(String id, GraphQLClientRequest request, FluxSink<JsonNode> sink) {
            this.id = id;
            this.request = request;
            this.sink = sink;
        }
    }

    private final class SessionConnection implements GraphQLWsClientEndpoint.Listener {

        private final ConnectionKey key;
        // the reconnections that led to this connection since the last acknowledged one
        private volatile int reconnects;
        private final ConcurrentHashMap<String, ActiveSubscription> operations = new ConcurrentHashMap<>();
        private final AtomicBoolean acknowledged = new AtomicBoolean();
        private final AtomicBoolean connectionClosed = new AtomicBoolean();
        private final AtomicBoolean awaitingPong = new AtomicBoolean();
        private volatile @Nullable GraphQLWsClientEndpoint endpoint;
        private volatile @Nullable Disposable ackTimeoutTask;
        private volatile @Nullable Disposable keepAliveTask;
        private volatile @Nullable Disposable connectDisposable;
        private volatile @Nullable Disposable reconnectTask;

        SessionConnection(ConnectionKey key, int reconnects) {
            this.key = key;
            this.reconnects = reconnects;
        }

        boolean isClosed() {
            return connectionClosed.get();
        }

        void connect() {
            MutableHttpRequest<?> upgrade = HttpRequest.GET(path);
            key.headers().forEach(upgrade::header);
            connectDisposable = Mono.from(client.connect(GraphQLWsClientEndpoint.class, upgrade))
                .doOnNext(ep -> openWith(ep, key.params()))
                .subscribe(
                    ignored -> { },
                    err -> handleDrop(err, CloseReason.INTERNAL_ERROR, true)
                );
        }

        private void openWith(GraphQLWsClientEndpoint ep, Map<String, Object> params) {
            if (connectionClosed.get() || closed) {
                ep.close(CloseReason.NORMAL);
                return;
            }
            this.endpoint = ep;
            ep.listen(this);
            Map<String, Object> init = new LinkedHashMap<>();
            init.put("type", "connection_init");
            if (!params.isEmpty()) {
                init.put("payload", params);
            }
            send(init);
            scheduleAckTimeout();
        }

        void subscribe(ActiveSubscription subscription) {
            if (acknowledged.get() && !connectionClosed.get()) {
                sendSubscribe(subscription);
            }
        }

        /**
         * Completes a cancelled subscription, if it was sent on this connection: after its
         * subscribe message, which may be being written.
         */
        void sendComplete(ActiveSubscription subscription) {
            synchronized (subscription.sendLock) {
                if (subscription.sentOn == this && acknowledged.get() && !connectionClosed.get()) {
                    send(Map.of("id", subscription.id, "type", "complete"));
                }
                subscription.sentOn = null;
            }
        }

        private void sendSubscribe(ActiveSubscription subscription) {
            synchronized (subscription.sendLock) {
                // a connection that the subscription has left, for one that replaced it once this
                // one dropped, never sends it: the replacement owns it, and completes it there
                if (subscription.done.get() || subscription.sentOn == this
                        || subscription.connection != this || connectionClosed.get()) {
                    return;
                }
                Map<String, Object> msg = new LinkedHashMap<>();
                msg.put("id", subscription.id);
                msg.put("type", "subscribe");
                msg.put("payload", subscription.request.toBody());
                String json;
                try {
                    json = jsonMapper.writeValueAsString(msg);
                } catch (IOException | RuntimeException e) {
                    // the variables of this subscription cannot be written: it fails alone, and the
                    // connection goes on with the others
                    failOperation(this, subscription, e);
                    return;
                }
                // checked again once the message is written: a cancellation on this thread, while
                // it was written, finds it not yet sent
                if (subscription.done.get() || subscription.connection != this) {
                    return;
                }
                subscription.sentOn = this;
                sendText(json);
            }
        }

        private void scheduleAckTimeout() {
            ackTimeoutTask = Schedulers.parallel().schedule(() -> {
                if (!acknowledged.get() && !connectionClosed.get()) {
                    handleDrop(new IllegalStateException("The GraphQL service did not acknowledge the WebSocket connection within "
                            + ackTimeout.toMillis() + "ms"),
                        new CloseReason(4408, "Connection initialisation timeout"),
                        false);
                }
            }, ackTimeout.toMillis(), TimeUnit.MILLISECONDS);
        }

        private void scheduleKeepAlive() {
            if (keepAlive == null || keepAlive.isZero() || keepAlive.isNegative()) {
                return;
            }
            long intervalMs = keepAlive.toMillis();
            keepAliveTask = Schedulers.parallel().schedulePeriodically(() -> {
                if (connectionClosed.get() || !acknowledged.get()) {
                    return;
                }
                if (awaitingPong.getAndSet(true)) {
                    handleDrop(new IllegalStateException("The GraphQL service did not answer WebSocket ping keep-alive"),
                        new CloseReason(4408, "Keep-alive timeout"),
                        true);
                    return;
                }
                send(Map.of("type", "ping"));
            }, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
        }

        @Override
        public void onMessage(String text) {
            if (connectionClosed.get()) {
                return;
            }
            JsonNode message;
            try {
                message = jsonMapper.readValue(text, MESSAGE);
            } catch (IOException | RuntimeException e) {
                handleDrop(new IllegalStateException("The GraphQL service sent a message that is not JSON: " + text, e),
                    new CloseReason(4400, "Invalid message"),
                    false);
                return;
            }
            JsonNode type = message.isObject() ? message.get("type") : null;
            String typeName = type != null && type.isString() ? type.getStringValue() : "";
            switch (typeName) {
                case "connection_ack" -> {
                    if (acknowledged.compareAndSet(false, true)) {
                        cancelAckTimeout();
                        reconnects = 0;
                        scheduleKeepAlive();
                        for (ActiveSubscription sub : this.operations.values()) {
                            sendSubscribe(sub);
                        }
                    }
                }
                case "ping" -> send(Map.of("type", "pong"));
                case "pong" -> awaitingPong.set(false);
                case "next" -> {
                    String id = messageId(message);
                    JsonNode payload = message.get("payload");
                    if (!GraphQLResponses.isResponse(payload)) {
                        handleDrop(new IllegalStateException("The GraphQL service sent a next message whose payload is not a GraphQL"
                            + " response: " + GraphQLResponses.REQUIREMENTS), new CloseReason(4400, "Invalid message"), false);
                    } else if (id != null && payload != null) {
                        ActiveSubscription sub = this.operations.get(id);
                        if (sub != null && !sub.done.get()) {
                            sub.sink.next(payload);
                        }
                    }
                }
                case "error" -> {
                    String id = messageId(message);
                    JsonNode payload = message.get("payload");
                    JsonNode response = JsonNode.createObjectNode(Map.of("errors", payload == null ? JsonNode.nullNode() : payload));
                    if (!GraphQLResponses.isErrorResponse(response)) {
                        handleDrop(new IllegalStateException("The GraphQL service sent an error message whose payload is not a GraphQL"
                            + " error list: it needs a non-empty list of errors with messages"),
                            new CloseReason(4400, "Invalid message"), false);
                    } else if (id != null) {
                        deliverOperationError(this, id, response);
                    }
                }
                case "complete" -> {
                    String id = messageId(message);
                    if (id != null) {
                        completeOperation(this, id);
                    }
                }
                default -> handleDrop(new IllegalStateException("The GraphQL service sent an unexpected message: " + text),
                    new CloseReason(4400, "Unexpected message"), false);
            }
        }

        @Override
        public void onClose(CloseReason reason) {
            boolean reconnectable = reason.getCode() < 4400 || reason.getCode() >= 4500;
            handleDrop(new IllegalStateException("The GraphQL service closed the WebSocket connection: " + reason.getCode()
                + " " + reason.getReason()), reason, reconnectable);
        }

        private static @Nullable String messageId(JsonNode message) {
            JsonNode id = message.get("id");
            return id != null && id.isString() ? id.getStringValue() : null;
        }

        void shutdown(CloseReason reason) {
            if (!connectionClosed.compareAndSet(false, true)) {
                return;
            }
            cancelTimers();
            GraphQLWsClientEndpoint ep = endpoint;
            if (ep != null) {
                ep.close(reason);
            }
        }

        private void handleDrop(Throwable error, CloseReason reason, boolean reconnectable) {
            if (!connectionClosed.compareAndSet(false, true)) {
                return;
            }
            cancelTimers();
            GraphQLWsClientEndpoint ep = endpoint;
            if (ep != null) {
                ep.close(reason);
            }
            onConnectionDropped(this, error, reconnectable);
        }

        void send(Map<String, Object> message) {
            if (endpoint == null) {
                return;
            }
            String json = write(message);
            if (json != null) {
                sendText(json);
            }
        }

        private @Nullable String write(Map<String, Object> message) {
            try {
                return jsonMapper.writeValueAsString(message);
            } catch (IOException e) {
                handleDrop(e, CloseReason.INTERNAL_ERROR, false);
                return null;
            }
        }

        private void sendText(String json) {
            GraphQLWsClientEndpoint ep = endpoint;
            if (ep == null) {
                return;
            }
            ep.send(json).whenComplete((sent, error) -> {
                if (error != null) {
                    handleDrop(error, CloseReason.INTERNAL_ERROR, true);
                }
            });
        }

        private void cancelAckTimeout() {
            Disposable task = ackTimeoutTask;
            if (task != null) {
                task.dispose();
            }
        }

        private void cancelTimers() {
            cancelAckTimeout();
            Disposable pingTask = keepAliveTask;
            if (pingTask != null) {
                pingTask.dispose();
            }
            Disposable connecting = connectDisposable;
            if (connecting != null) {
                connecting.dispose();
            }
            Disposable reconnecting = reconnectTask;
            if (reconnecting != null) {
                reconnecting.dispose();
            }
        }
    }
}
