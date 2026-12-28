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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
import java.util.concurrent.ThreadLocalRandom;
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

    private static final Logger LOG = LoggerFactory.getLogger(WebSocketGraphQLClientTransport.class);
    private static final Argument<JsonNode> MESSAGE = Argument.of(JsonNode.class);
    private static final long MAX_RECONNECT_DELAY_MILLIS = 30_000;
    private static final String PAYLOAD = "payload";
    private static final String INVALID_MESSAGE = "Invalid message";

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
     * @param ackTimeout       how long to wait for the connection to open and its {@code connection_ack}
     * @param connectionParams gives the payload of {@code connection_init} for each subscription,
     *                         and again for each reconnection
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
     * @param ackTimeout        how long to wait for the connection to open and its {@code connection_ack}
     * @param connectionParams  gives the payload of {@code connection_init} for each subscription,
     *                          and again for each reconnection
     * @param keepAlive         client ping interval, or null / zero to disable
     * @param reconnectAttempts max consecutive reconnect attempts after unexpected disconnect
     * @param reconnectDelay    delay before the first reconnect attempt, which doubles with each further one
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
        Map<String, String> connectionHeaders = Map.copyOf(headers);
        return executeSubscription(request, () -> Mono.just(connectionHeaders));
    }

    /**
     * Runs a subscription over a multiplexed WebSocket connection: one that was opened with the
     * same headers and {@code connection_init} payload, or else a new one. The headers and the
     * payload are resolved for the subscription, and again each time it is reconnected after its
     * connection dropped, so that a reconnection opens the connection with the current ones,
     * such as a refreshed token.
     *
     * @param request the request
     * @param headers gives the headers of the HTTP request that opens the connection
     * @return the payload of each {@code next} message, a GraphQL response; an {@code error}
     * message is given as a response with its errors, which ends that subscription
     */
    public Flux<JsonNode> executeSubscription(GraphQLClientRequest request,
                                              Supplier<? extends Publisher<Map<String, String>>> headers) {
        if (closed) {
            return Flux.error(new IllegalStateException("The GraphQL WebSocket transport has been closed"));
        }
        return Flux.deferContextual(context -> {
            // the headers and the payload are resolved in the context of the subscription, a
            // reconnection's included, and decide the connection it may share
            Supplier<Mono<ConnectionKey>> keys = () -> supplied(headers)
                .flatMap(resolvedHeaders -> supplied(connectionParams)
                    .map(params -> new ConnectionKey(Collections.unmodifiableMap(new LinkedHashMap<>(resolvedHeaders)),
                        Collections.unmodifiableMap(new LinkedHashMap<>(params)))))
                .contextWrite(context);
            return keys.get().flatMapMany(key -> Flux.<JsonNode>create(sink -> {
                String opId = String.valueOf(operationIds.getAndIncrement());
                ActiveSubscription subscription = new ActiveSubscription(opId, request, sink, keys);
                operations.put(opId, subscription);
                sink.onDispose(() -> cancelOperation(opId));
                attach(subscription, key, null);
            }));
        });
    }

    /**
     * Gives the headers or the payload that open a connection. An error is given as an exception,
     * as Reactor throws some, such as a {@link LinkageError}, to the source rather than to the
     * subscriber, which would wait forever.
     */
    private static <T> Mono<Map<String, T>> supplied(Supplier<? extends Publisher<Map<String, T>>> supplier) {
        try {
            return Mono.from(supplier.get())
                .onErrorMap(Error.class, WebSocketGraphQLClientTransport::exception)
                .defaultIfEmpty(Map.of());
        } catch (Error e) {
            throw exception(e);
        }
    }

    private static IllegalStateException exception(Error error) {
        return new IllegalStateException("The GraphQL subscription failed", error);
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
            sub.fail(new IllegalStateException("The GraphQL WebSocket client transport was closed"));
            sub.disposeResolution();
        }
        for (SessionConnection connection : toClose) {
            connection.shutdown(CloseReason.NORMAL);
        }
    }

    /**
     * Puts a subscription on the connection of its headers and payload, which is opened, or is
     * already open and subscribes it. A cancellation of the subscription takes the same lock, so
     * that it finds the subscription either before it is moved, or on the connection it is moved to.
     *
     * @param subscription the subscription
     * @param key          the headers and the payload it resolved
     * @param from         the connection it leaves, which is not opened, or null for a new subscription
     */
    private void attach(ActiveSubscription subscription, ConnectionKey key, @Nullable SessionConnection from) {
        SessionConnection connection;
        boolean opens;
        synchronized (connectionLock) {
            if (from != null && !leave(from, subscription)) {
                return;
            }
            if (closed || subscription.done.get()) {
                operations.remove(subscription.id, subscription);
                subscription.fail(new IllegalStateException("The GraphQL WebSocket transport has been closed"));
                return;
            }
            connection = connections.get(key);
            opens = connection == null || connection.isClosed();
            if (opens) {
                connection = open(key, from);
            }
            subscription.connection = connection;
            if (connection == null) {
                operations.remove(subscription.id, subscription);
            } else {
                connection.operations.put(subscription.id, subscription);
            }
        }
        if (connection == null) {
            // only a subscription that leaves a connection is refused one, see open(...)
            Throwable dropped = from.dropped;
            subscription.fail(dropped != null ? dropped
                : new IllegalStateException("The GraphQL WebSocket connection closed, and no reconnect attempt is left"));
        } else if (opens) {
            connection.connect();
        } else {
            connection.subscribe(subscription);
        }
    }

    /**
     * Takes a subscription off the connection it leaves, under the lock.
     *
     * @return whether it was still on that connection
     */
    private static boolean leave(SessionConnection from, ActiveSubscription subscription) {
        if (subscription.connection != from) {
            return false;
        }
        from.operations.remove(subscription.id, subscription);
        return true;
    }

    /**
     * Registers the connection a subscription opens, under the lock.
     *
     * @return the connection, or null if the subscription comes from one that dropped once the
     * reconnect attempts are spent: it joins a connection that is open, but opens none of its own
     */
    private @Nullable SessionConnection open(ConnectionKey key, @Nullable SessionConnection from) {
        int reconnects = from == null ? 0 : from.reconnects;
        if (from != null && reconnects > reconnectAttempts) {
            return null;
        }
        SessionConnection connection = new SessionConnection(key, reconnects);
        connections.put(key, connection);
        return connection;
    }

    private void cancelOperation(String opId) {
        ActiveSubscription subscription = operations.remove(opId);
        if (subscription == null) {
            return;
        }
        SessionConnection connection;
        // under the lock that moves subscriptions between connections, so that it is not moved
        // to another connection once it was taken off this one
        synchronized (connectionLock) {
            subscription.done.set(true);
            connection = subscription.connection;
            if (connection != null) {
                connection.operations.remove(opId, subscription);
            }
        }
        subscription.disposeResolution();
        if (connection != null) {
            connection.sendComplete(subscription);
            maybeCloseIdleConnection(connection);
        }
    }

    private void completeOperation(SessionConnection connection, String opId) {
        ActiveSubscription subscription = connection.operations.remove(opId);
        if (subscription != null) {
            operations.remove(opId);
            subscription.end(FluxSink::complete);
        }
        maybeCloseIdleConnection(connection);
    }

    private void deliverOperationError(SessionConnection connection, String opId, JsonNode errorResponse) {
        ActiveSubscription subscription = connection.operations.remove(opId);
        if (subscription != null) {
            operations.remove(opId);
            subscription.end(sink -> {
                sink.next(errorResponse);
                sink.complete();
            });
        }
        maybeCloseIdleConnection(connection);
    }

    private void failOperation(SessionConnection connection, ActiveSubscription subscription, Throwable error) {
        connection.operations.remove(subscription.id, subscription);
        operations.remove(subscription.id, subscription);
        subscription.fail(error);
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
        SessionConnection resolving = null;
        synchronized (connectionLock) {
            if (connections.get(failedConnection.key) == failedConnection) {
                connections.remove(failedConnection.key);
            }
            SessionConnection replacement = connections.get(failedConnection.key);
            if (!closed && reconnectable && replacement != null && !replacement.isClosed()) {
                // a subscription opened another connection the same way, once this one was
                // closing: the subscriptions resolve their own headers and payload again now, as
                // they do to reconnect, and go on the connection those decide, which may be that one
                // a reconnection, as a subscription whose headers changed opens a connection of its
                // own, which it may only while reconnect attempts are left
                resolving = new SessionConnection(failedConnection.key, failedConnection.reconnects + 1);
                resolving.dropped = error;
                resolving.connectionClosed.set(true);
                for (ActiveSubscription subscription : failedConnection.operations.values()) {
                    subscription.connection = resolving;
                    resolving.operations.put(subscription.id, subscription);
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
                long delayMs = reconnectDelayMillis(reconnectDelay, attempt, ThreadLocalRandom.current().nextDouble());
                reconnecting.reconnectTask = Schedulers.parallel().schedule(() -> reconnect(reconnecting), delayMs,
                    TimeUnit.MILLISECONDS);
                return;
            } else {
                toFail = new ArrayList<>(failedConnection.operations.values());
                failedConnection.operations.clear();
            }
        }
        if (resolving != null) {
            resolve(resolving);
        }
        for (ActiveSubscription sub : toFail) {
            operations.remove(sub.id);
            sub.fail(error);
        }
    }

    /**
     * @param initial the delay of the first attempt
     * @param attempt the number of the attempt, from 1
     * @param random  a random number from 0 to 1
     * @return how long the attempt waits: from half to all of a delay that doubles with each attempt
     */
    static long reconnectDelayMillis(Duration initial, int attempt, double random) {
        long first = initial.toMillis();
        long delay = Math.max(first, (long) Math.min(MAX_RECONNECT_DELAY_MILLIS, first * Math.pow(2, attempt - 1.0)));
        long half = delay / 2;
        return half + Math.round((delay - half) * random);
    }

    /**
     * Reconnects the subscriptions of a connection that dropped, which wait on a connection that
     * is not opened, {@code waiting}, until the reconnect delay has passed: from then on, new
     * subscriptions no longer join it, and each of its subscriptions is resolved again.
     */
    private void reconnect(SessionConnection waiting) {
        synchronized (connectionLock) {
            if (connections.get(waiting.key) != waiting) {
                // it was shut down, once it had no subscriptions, or the transport was closed
                return;
            }
            connections.remove(waiting.key);
            waiting.connectionClosed.set(true);
            if (closed) {
                return;
            }
        }
        resolve(waiting);
    }

    /**
     * Resolves the headers and the {@code connection_init} payload of each subscription of a
     * connection that is not opened, {@code waiting}, again, which may have changed since, such
     * as a token that was refreshed: each subscription goes, as soon as its own are resolved, on
     * the connection they decide, which is opened, or is already open and subscribes it.
     */
    private void resolve(SessionConnection waiting) {
        for (ActiveSubscription subscription : new ArrayList<>(waiting.operations.values())) {
            try {
                resolve(waiting, subscription);
            } catch (RuntimeException | Error e) {
                failOperation(waiting, subscription, e);
            }
        }
    }

    private void resolve(SessionConnection waiting, ActiveSubscription subscription) {
        Disposable resolution = Mono.defer(subscription.keys)
            .subscribe(
                key -> attach(subscription, key, waiting),
                // its headers or payload could not be resolved: it fails alone
                error -> failOperation(waiting, subscription, error));
        subscription.resolution = resolution;
        if (subscription.done.get()) {
            // it was cancelled while it was resolved
            resolution.dispose();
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
        ConnectionKey {
            Map<String, String> normalized = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            headers.forEach((k, v) -> normalized.put(k.toLowerCase(java.util.Locale.ROOT), v));
            headers = Collections.unmodifiableMap(normalized);
        }
    }

    @SuppressWarnings("java:S3077") // volatile publishes the references; what they refer to is safe to share, or has its own lock
    private static final class ActiveSubscription {

        final String id;
        final GraphQLClientRequest request;
        final FluxSink<JsonNode> sink;
        final AtomicBoolean done = new AtomicBoolean();
        // resolves the headers and the payload of its connection again, in its context
        final Supplier<Mono<ConnectionKey>> keys;
        volatile @Nullable SessionConnection connection;
        // resolves its headers and payload again, to reconnect it
        volatile @Nullable Disposable resolution;
        // writes the subscribe and complete messages of the subscription one at a time, so that a
        // cancellation cannot complete it before the subscribe message that is being written
        final Object sendLock = new Object();
        // the connection the subscription was sent on, guarded by sendLock: it is sent once on
        // each connection, whether by the acknowledgement or by its registration, which can
        // happen at the same time. It goes with the subscription, so a connection keeps nothing of
        // the subscriptions that have ended
        @Nullable SessionConnection sentOn;

        ActiveSubscription(String id, GraphQLClientRequest request, FluxSink<JsonNode> sink,
                           Supplier<Mono<ConnectionKey>> keys) {
            this.id = id;
            this.request = request;
            this.sink = sink;
            this.keys = keys;
        }

        void fail(Throwable error) {
            end(events -> events.error(error instanceof Error e ? exception(e) : error));
        }

        void end(Consumer<FluxSink<JsonNode>> signal) {
            if (done.compareAndSet(false, true)) {
                signal(signal);
            }
        }

        /**
         * Signals the subscriber: what it throws is its own, and does not reach the connection,
         * which it shares with other subscriptions.
         *
         * @return whether the subscriber took the signal
         */
        boolean signal(Consumer<FluxSink<JsonNode>> signal) {
            try {
                signal.accept(sink);
                return true;
            } catch (RuntimeException | Error e) {
                LOG.warn("The subscriber of a GraphQL subscription failed", e);
                return false;
            }
        }

        void disposeResolution() {
            Disposable pending = resolution;
            if (pending != null) {
                pending.dispose();
            }
        }
    }

    @SuppressWarnings("java:S3077") // volatile publishes the references; what they refer to is safe to share, or has its own lock
    private final class SessionConnection implements GraphQLWsClientEndpoint.Listener {

        private final ConnectionKey key;
        // the reconnections that led to this connection since the last one that carried a message
        private volatile int reconnects;
        // why the connection whose subscriptions this one carries dropped, for those that cannot reconnect
        private volatile @Nullable Throwable dropped;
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
            // from here, as a service may accept the connection and never answer the upgrade
            scheduleAckTimeout();
            try {
                MutableHttpRequest<?> upgrade = HttpRequest.GET(path);
                key.headers().forEach(upgrade::header);
                connectDisposable = Mono.from(client.connect(GraphQLWsClientEndpoint.class, upgrade))
                    .doOnNext(ep -> openWith(ep, key.params()))
                    .subscribe(
                        ignored -> { },
                        err -> handleDrop(err, CloseReason.INTERNAL_ERROR, true)
                    );
                if (connectionClosed.get()) {
                    // it closed before there was a connect to cancel
                    cancelTimers();
                }
            } catch (RuntimeException | Error e) {
                // the subscriptions that joined the connection meanwhile wait for it as well
                handleDrop(e, CloseReason.INTERNAL_ERROR, true);
            }
        }

        private void openWith(GraphQLWsClientEndpoint ep, Map<String, Object> params) {
            // set before the check: a connection that closes meanwhile either finds the endpoint and
            // closes it, or is found closed here
            this.endpoint = ep;
            if (connectionClosed.get() || closed) {
                closeEndpoint(CloseReason.NORMAL);
                return;
            }
            ep.listen(this);
            Map<String, Object> init = new LinkedHashMap<>();
            init.put("type", "connection_init");
            if (!params.isEmpty()) {
                init.put(PAYLOAD, params);
            }
            send(init);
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
                msg.put(PAYLOAD, subscription.request.toBody());
                String json;
                try {
                    json = jsonMapper.writeValueAsString(msg);
                } catch (IOException | RuntimeException | Error e) {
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
                    boolean opened = endpoint != null;
                    // a connection that does not open may be tried again, as one that fails to open;
                    // a service that opens it but does not take its connection_init may not
                    handleDrop(new IllegalStateException("The GraphQL service did not " + (opened ? "acknowledge" : "open")
                            + " the WebSocket connection within " + ackTimeout.toMillis() + "ms"),
                        new CloseReason(4408, "Connection initialisation timeout"),
                        !opened);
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
            @Nullable JsonNode message;
            try {
                message = jsonMapper.readValue(text, MESSAGE);
            } catch (IOException | RuntimeException e) {
                // describes the message, rather than quoting it as the error of the parser does
                refuse(new IllegalStateException("The GraphQL service sent a message that is not JSON"), INVALID_MESSAGE);
                return;
            }
            if (acknowledged.get()) {
                // not at the acknowledgement: a service that fails right after it would be reconnected
                // to forever
                reconnects = 0;
            }
            switch (messageType(message)) {
                case "connection_ack" -> onAcknowledged();
                case "ping" -> send(Map.of("type", "pong"));
                case "pong" -> awaitingPong.set(false);
                case "next" -> onNext(messageId(message), message.get(PAYLOAD));
                case "error" -> onError(messageId(message), message.get(PAYLOAD));
                case "complete" -> {
                    String id = messageId(message);
                    if (id != null) {
                        completeOperation(this, id);
                    }
                }
                default -> refuse(new IllegalStateException("The GraphQL service sent an unexpected message: its type is not one"
                    + " of the " + PROTOCOL + " protocol"), "Unexpected message");
            }
        }

        private void onAcknowledged() {
            if (acknowledged.compareAndSet(false, true)) {
                cancelAckTimeout();
                scheduleKeepAlive();
                for (ActiveSubscription sub : this.operations.values()) {
                    sendSubscribe(sub);
                }
            }
        }

        private void onNext(@Nullable String id, @Nullable JsonNode payload) {
            if (!GraphQLResponses.isResponse(payload)) {
                refuse(new IllegalStateException("The GraphQL service sent a next message whose payload is not a GraphQL"
                    + " response: " + GraphQLResponses.REQUIREMENTS), INVALID_MESSAGE);
            } else if (id != null && payload != null) {
                ActiveSubscription sub = this.operations.get(id);
                if (sub != null && !sub.done.get() && !sub.signal(sink -> sink.next(payload))) {
                    // it takes no more events
                    cancelOperation(id);
                }
            }
        }

        private void onError(@Nullable String id, @Nullable JsonNode payload) {
            JsonNode response = JsonNode.createObjectNode(Map.of("errors", payload == null ? JsonNode.nullNode() : payload));
            if (!GraphQLResponses.isErrorResponse(response)) {
                refuse(new IllegalStateException("The GraphQL service sent an error message whose payload is not a GraphQL"
                    + " error list: it needs a non-empty list of errors with messages"), INVALID_MESSAGE);
            } else if (id != null) {
                deliverOperationError(this, id, response);
            }
        }

        /**
         * Closes the connection over a message that breaks the protocol, which a reconnection would not mend.
         */
        private void refuse(IllegalStateException error, String reason) {
            handleDrop(error, new CloseReason(4400, reason), false);
        }

        @Override
        public void onClose(CloseReason reason) {
            boolean reconnectable = reason.getCode() < 4400 || reason.getCode() >= 4500;
            handleDrop(new IllegalStateException("The GraphQL service closed the WebSocket connection: " + reason.getCode()
                + " " + reason.getReason()), reason, reconnectable);
        }

        private static String messageType(@Nullable JsonNode message) {
            JsonNode type = message != null && message.isObject() ? message.get("type") : null;
            return type != null && type.isString() ? type.getStringValue() : "";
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
            closeEndpoint(reason);
        }

        /**
         * The subscriptions of the connection end, or reconnect, even if it cannot be closed.
         */
        private void closeEndpoint(CloseReason reason) {
            GraphQLWsClientEndpoint ep = endpoint;
            if (ep != null) {
                try {
                    ep.close(reason);
                } catch (RuntimeException | Error e) {
                    LOG.warn("A GraphQL WebSocket connection could not be closed", e);
                }
            }
        }

        private void handleDrop(Throwable error, CloseReason reason, boolean reconnectable) {
            if (!connectionClosed.compareAndSet(false, true)) {
                return;
            }
            cancelTimers();
            closeEndpoint(reason);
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
            } catch (IOException | RuntimeException | Error e) {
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
