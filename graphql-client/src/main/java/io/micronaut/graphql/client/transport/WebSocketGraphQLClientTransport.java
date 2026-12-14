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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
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
    private final ConcurrentHashMap<String, ActiveSubscription> operations = new ConcurrentHashMap<>();
    private final Object connectionLock = new Object();
    private @Nullable SessionConnection activeConnection;
    private @Nullable Disposable reconnectTask;
    private int consecutiveReconnects;
    private volatile boolean closed;

    /**
     * @param client           the WebSocket client
     * @param path             the path of the WebSocket endpoint, such as {@code /graphql-ws}
     * @param jsonMapper       writes and reads the messages
     * @param ackTimeout       how long to wait for {@code connection_ack}
     * @param connectionParams gives the payload of {@code connection_init} for each connection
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
     * @param connectionParams  gives the payload of {@code connection_init} for each connection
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
     * Runs a subscription over the multiplexed WebSocket transport.
     *
     * @param request   the request
     * @param customize customizes the HTTP request that opens the connection, such as with headers
     * @return the payload of each {@code next} message, a GraphQL response; an {@code error}
     * message is given as a response with its errors, which ends that subscription
     */
    public Flux<JsonNode> executeSubscription(GraphQLClientRequest request, Consumer<MutableHttpRequest<?>> customize) {
        if (closed) {
            return Flux.error(new IllegalStateException("The GraphQL WebSocket transport has been closed"));
        }
        return Flux.create(sink -> {
            String opId = String.valueOf(operationIds.getAndIncrement());
            ActiveSubscription subscription = new ActiveSubscription(opId, request, sink);
            operations.put(opId, subscription);
            sink.onDispose(() -> cancelOperation(opId));
            ensureConnectedAndSubscribe(subscription, customize);
        });
    }

    @Override
    public void close() {
        closed = true;
        SessionConnection connectionToClose;
        Disposable pendingReconnect;
        List<ActiveSubscription> remaining = new ArrayList<>();
        synchronized (connectionLock) {
            connectionToClose = activeConnection;
            activeConnection = null;
            pendingReconnect = reconnectTask;
            reconnectTask = null;
        }
        if (pendingReconnect != null) {
            pendingReconnect.dispose();
        }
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
        if (connectionToClose != null) {
            connectionToClose.shutdown(CloseReason.NORMAL);
        }
    }

    private void ensureConnectedAndSubscribe(ActiveSubscription subscription, Consumer<MutableHttpRequest<?>> customize) {
        SessionConnection current;
        boolean needNew = false;
        synchronized (connectionLock) {
            if (closed) {
                if (subscription.done.compareAndSet(false, true)) {
                    subscription.sink.error(new IllegalStateException("The GraphQL WebSocket transport has been closed"));
                }
                operations.remove(subscription.id);
                return;
            }
            current = activeConnection;
            if (current == null || current.isClosed()) {
                current = new SessionConnection(customize);
                activeConnection = current;
                needNew = true;
            }
        }
        if (needNew) {
            current.connect();
        } else {
            current.subscribe(subscription);
        }
    }

    private void cancelOperation(String opId) {
        ActiveSubscription subscription = operations.remove(opId);
        if (subscription == null) {
            return;
        }
        subscription.done.set(true);
        SessionConnection closeCandidate = null;
        synchronized (connectionLock) {
            SessionConnection current = activeConnection;
            if (current != null) {
                current.sendComplete(opId);
                if (operations.isEmpty()) {
                    activeConnection = null;
                    closeCandidate = current;
                }
            }
        }
        if (closeCandidate != null) {
            closeCandidate.shutdown(CloseReason.NORMAL);
        }
    }

    private void completeOperation(String opId) {
        ActiveSubscription subscription = operations.remove(opId);
        if (subscription != null && subscription.done.compareAndSet(false, true)) {
            subscription.sink.complete();
        }
        maybeCloseIdleConnection();
    }

    private void deliverOperationError(String opId, JsonNode errorResponse) {
        ActiveSubscription subscription = operations.remove(opId);
        if (subscription != null && subscription.done.compareAndSet(false, true)) {
            subscription.sink.next(errorResponse);
            subscription.sink.complete();
        }
        maybeCloseIdleConnection();
    }

    private void maybeCloseIdleConnection() {
        if (!operations.isEmpty()) {
            return;
        }
        SessionConnection closeCandidate = null;
        synchronized (connectionLock) {
            if (operations.isEmpty() && activeConnection != null) {
                closeCandidate = activeConnection;
                activeConnection = null;
            }
        }
        if (closeCandidate != null) {
            closeCandidate.shutdown(CloseReason.NORMAL);
        }
    }

    private void onConnectionDropped(SessionConnection failedConnection, Throwable error, boolean reconnectable) {
        List<ActiveSubscription> toFail;
        Consumer<MutableHttpRequest<?>> customize = failedConnection.customize;
        synchronized (connectionLock) {
            if (activeConnection != failedConnection) {
                return;
            }
            activeConnection = null;
            if (!closed && reconnectable && !operations.isEmpty() && consecutiveReconnects < reconnectAttempts) {
                consecutiveReconnects++;
                int attempt = consecutiveReconnects;
                SessionConnection reconnecting = new SessionConnection(customize);
                activeConnection = reconnecting;
                long delayMs = reconnectDelay.toMillis() * attempt;
                reconnectTask = Schedulers.parallel().schedule(() -> {
                    synchronized (connectionLock) {
                        if (closed || operations.isEmpty() || activeConnection != reconnecting) {
                            if (activeConnection == reconnecting) {
                                activeConnection = null;
                            }
                            return;
                        }
                    }
                    reconnecting.connect();
                }, delayMs, TimeUnit.MILLISECONDS);
                return;
            }
            toFail = new ArrayList<>();
            for (String key : new ArrayList<>(operations.keySet())) {
                ActiveSubscription sub = operations.remove(key);
                if (sub != null) {
                    toFail.add(sub);
                }
            }
        }
        for (ActiveSubscription sub : toFail) {
            if (sub.done.compareAndSet(false, true)) {
                sub.sink.error(error);
            }
        }
    }

    private static final class ActiveSubscription {

        final String id;
        final GraphQLClientRequest request;
        final FluxSink<JsonNode> sink;
        final AtomicBoolean done = new AtomicBoolean();

        ActiveSubscription(String id, GraphQLClientRequest request, FluxSink<JsonNode> sink) {
            this.id = id;
            this.request = request;
            this.sink = sink;
        }
    }

    private final class SessionConnection implements GraphQLWsClientEndpoint.Listener {

        private final Consumer<MutableHttpRequest<?>> customize;
        private final AtomicBoolean acknowledged = new AtomicBoolean();
        private final AtomicBoolean connectionClosed = new AtomicBoolean();
        private final AtomicBoolean awaitingPong = new AtomicBoolean();
        private volatile @Nullable GraphQLWsClientEndpoint endpoint;
        private volatile @Nullable Disposable ackTimeoutTask;
        private volatile @Nullable Disposable keepAliveTask;
        private volatile @Nullable Disposable connectDisposable;

        SessionConnection(Consumer<MutableHttpRequest<?>> customize) {
            this.customize = customize;
        }

        boolean isClosed() {
            return connectionClosed.get();
        }

        void connect() {
            connectDisposable = Mono.from(connectionParams.get())
                .defaultIfEmpty(Map.of())
                .flatMap(params -> {
                    MutableHttpRequest<?> upgrade = HttpRequest.GET(path);
                    customize.accept(upgrade);
                    return Mono.from(client.connect(GraphQLWsClientEndpoint.class, upgrade))
                        .doOnNext(ep -> openWith(ep, params));
                })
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

        void sendComplete(String opId) {
            if (acknowledged.get() && !connectionClosed.get()) {
                send(Map.of("id", opId, "type", "complete"));
            }
        }

        private void sendSubscribe(ActiveSubscription subscription) {
            if (subscription.done.get()) {
                return;
            }
            Map<String, Object> msg = new LinkedHashMap<>();
            msg.put("id", subscription.id);
            msg.put("type", "subscribe");
            msg.put("payload", subscription.request.toBody());
            send(msg);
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
                        synchronized (connectionLock) {
                            consecutiveReconnects = 0;
                        }
                        scheduleKeepAlive();
                        for (ActiveSubscription sub : operations.values()) {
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
                        ActiveSubscription sub = operations.get(id);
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
                        deliverOperationError(id, response);
                    }
                }
                case "complete" -> {
                    String id = messageId(message);
                    if (id != null) {
                        completeOperation(id);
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
            GraphQLWsClientEndpoint ep = endpoint;
            if (ep == null) {
                return;
            }
            String json;
            try {
                json = jsonMapper.writeValueAsString(message);
            } catch (IOException e) {
                handleDrop(e, CloseReason.INTERNAL_ERROR, false);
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
        }
    }
}
