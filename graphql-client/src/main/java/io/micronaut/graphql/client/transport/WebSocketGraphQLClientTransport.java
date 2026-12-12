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
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import io.micronaut.websocket.CloseReason;
import io.micronaut.websocket.WebSocketClient;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.Exceptions;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Runs subscriptions over WebSocket connections with the {@code graphql-transport-ws} protocol of
 * <a href="https://github.com/enisdenjo/graphql-ws/blob/master/PROTOCOL.md">graphql-ws</a>, one
 * connection for each subscription: the client sends {@code connection_init}, waits for
 * {@code connection_ack}, subscribes, and gives the payload of each {@code next} message until
 * {@code complete}. Cancelling the subscription sends {@code complete} and closes the
 * connection. The {@code ping} messages of the service are answered with {@code pong}.
 *
 * <p>A WebSocket gives the messages of the service as it sends them, so the events that the
 * subscriber has not requested yet are buffered, up to a maximum, past which the subscription
 * fails.</p>
 *
 * @since 6.0.0
 */
@Internal
public final class WebSocketGraphQLClientTransport {

    /**
     * The WebSocket subprotocol.
     */
    public static final String PROTOCOL = "graphql-transport-ws";

    private static final String OPERATION_ID = "1";
    private static final Argument<JsonNode> MESSAGE = Argument.of(JsonNode.class);

    private final WebSocketClient client;
    private final String path;
    private final JsonMapper jsonMapper;
    private final Duration ackTimeout;
    private final Supplier<Publisher<Map<String, Object>>> connectionParams;
    private final int maxBufferedEvents;

    /**
     * @param client            the WebSocket client
     * @param path              the path of the WebSocket endpoint, such as {@code /graphql-ws}
     * @param jsonMapper        writes and reads the messages
     * @param ackTimeout        how long to wait for {@code connection_ack}
     * @param connectionParams  gives the payload of {@code connection_init} for each connection
     * @param maxBufferedEvents the most events buffered for the subscriber
     */
    public WebSocketGraphQLClientTransport(WebSocketClient client, String path, JsonMapper jsonMapper, Duration ackTimeout,
                                           Supplier<Publisher<Map<String, Object>>> connectionParams, int maxBufferedEvents) {
        this.client = client;
        this.path = path;
        this.jsonMapper = jsonMapper;
        this.ackTimeout = ackTimeout;
        this.connectionParams = connectionParams;
        this.maxBufferedEvents = maxBufferedEvents;
    }

    /**
     * Runs a subscription.
     *
     * @param request   the request
     * @param customize customizes the HTTP request that opens the connection, such as with headers
     * @return the payload of each {@code next} message, a GraphQL response; an {@code error}
     * message is given as a response with its errors, which ends the subscription
     */
    public Flux<JsonNode> executeSubscription(GraphQLClientRequest request, Consumer<MutableHttpRequest<?>> customize) {
        return Mono.from(connectionParams.get())
            .defaultIfEmpty(Map.of())
            .flatMapMany(params -> {
                MutableHttpRequest<?> upgrade = HttpRequest.GET(path);
                customize.accept(upgrade);
                // once the endpoint is delivered, the connection is this subscription's to close
                return Mono.from(client.connect(GraphQLWsClientEndpoint.class, upgrade))
                    .flatMapMany(endpoint -> subscribe(endpoint, params, request));
            });
    }

    private Flux<JsonNode> subscribe(GraphQLWsClientEndpoint endpoint, Map<String, Object> params, GraphQLClientRequest request) {
        return Flux.<JsonNode>create(sink -> {
            Connection connection = new Connection(endpoint, sink, request);
            endpoint.listen(connection);
            sink.onDispose(connection::dispose);
            Map<String, Object> init = new LinkedHashMap<>();
            init.put("type", "connection_init");
            if (!params.isEmpty()) {
                init.put("payload", params);
            }
            connection.send(init);
            connection.scheduleAckTimeout();
        })
            // bound the buffered events: an overflow cancels the subscription, which closes the connection
            .onBackpressureBuffer(maxBufferedEvents)
            .onErrorMap(Exceptions::isOverflow, e -> new IllegalStateException("The subscriber of the GraphQL subscription fell more"
                + " than " + maxBufferedEvents + " events behind the service, the maximum that"
                + " micronaut.graphql.client.max-buffered-events sets", e));
    }

    /**
     * The state of a connection.
     */
    private final class Connection implements GraphQLWsClientEndpoint.Listener {

        private final GraphQLWsClientEndpoint endpoint;
        private final FluxSink<JsonNode> sink;
        private final GraphQLClientRequest request;
        private final AtomicBoolean acknowledged = new AtomicBoolean();
        private final AtomicBoolean done = new AtomicBoolean();
        private volatile reactor.core.@Nullable Disposable ackTimeoutTask;

        Connection(GraphQLWsClientEndpoint endpoint, FluxSink<JsonNode> sink, GraphQLClientRequest request) {
            this.endpoint = endpoint;
            this.sink = sink;
            this.request = request;
        }

        void scheduleAckTimeout() {
            ackTimeoutTask = Schedulers.parallel().schedule(() -> {
                if (!acknowledged.get()) {
                    fail(new IllegalStateException("The GraphQL service did not acknowledge the WebSocket connection within "
                        + ackTimeout.toMillis() + "ms"), new CloseReason(4408, "Connection initialisation timeout"));
                }
            }, ackTimeout.toMillis(), TimeUnit.MILLISECONDS);
        }

        @Override
        public void onMessage(String text) {
            JsonNode message;
            try {
                message = jsonMapper.readValue(text, MESSAGE);
            } catch (IOException | RuntimeException e) {
                fail(new IllegalStateException("The GraphQL service sent a message that is not JSON: " + text, e),
                    new CloseReason(4400, "Invalid message"));
                return;
            }
            JsonNode type = message.isObject() ? message.get("type") : null;
            String typeName = type != null && type.isString() ? type.getStringValue() : "";
            switch (typeName) {
                case "connection_ack" -> {
                    if (acknowledged.compareAndSet(false, true)) {
                        cancelAckTimeout();
                        Map<String, Object> subscribe = new LinkedHashMap<>();
                        subscribe.put("id", OPERATION_ID);
                        subscribe.put("type", "subscribe");
                        subscribe.put("payload", request.toBody());
                        send(subscribe);
                    }
                }
                case "ping" -> send(Map.of("type", "pong"));
                case "pong" -> {
                    // an answer to a ping, which this client does not send
                }
                case "next" -> {
                    JsonNode payload = message.get("payload");
                    if (!GraphQLResponses.isResponse(payload)) {
                        fail(new IllegalStateException("The GraphQL service sent a next message whose payload is not a GraphQL"
                            + " response: it has neither data nor errors"), new CloseReason(4400, "Invalid message"));
                    } else if (!done.get()) {
                        sink.next(payload);
                    }
                }
                case "error" -> {
                    // the operation was not executed, with the errors of its payload
                    JsonNode payload = message.get("payload");
                    if (done.compareAndSet(false, true)) {
                        sink.next(JsonNode.createObjectNode(Map.of("errors", payload == null ? JsonNode.nullNode() : payload)));
                        sink.complete();
                        endpoint.close(CloseReason.NORMAL);
                    }
                }
                case "complete" -> {
                    if (done.compareAndSet(false, true)) {
                        sink.complete();
                        endpoint.close(CloseReason.NORMAL);
                    }
                }
                default -> fail(new IllegalStateException("The GraphQL service sent an unexpected message: " + text),
                    new CloseReason(4400, "Unexpected message"));
            }
        }

        @Override
        public void onClose(CloseReason reason) {
            cancelAckTimeout();
            if (done.compareAndSet(false, true)) {
                sink.error(new IllegalStateException("The GraphQL service closed the WebSocket connection: " + reason.getCode()
                    + " " + reason.getReason()));
            }
        }

        void dispose() {
            cancelAckTimeout();
            if (done.compareAndSet(false, true)) {
                // cancelled by the subscriber: the service stops the operation
                if (acknowledged.get()) {
                    send(Map.of("id", OPERATION_ID, "type", "complete"));
                }
                endpoint.close(CloseReason.NORMAL);
            }
        }

        void send(Map<String, Object> message) {
            String json;
            try {
                json = jsonMapper.writeValueAsString(message);
            } catch (IOException e) {
                fail(e, CloseReason.INTERNAL_ERROR);
                return;
            }
            endpoint.send(json).whenComplete((sent, error) -> {
                if (error != null) {
                    fail(error, CloseReason.INTERNAL_ERROR);
                }
            });
        }

        private void fail(Throwable error, CloseReason reason) {
            cancelAckTimeout();
            if (done.compareAndSet(false, true)) {
                sink.error(error);
                endpoint.close(reason);
            }
        }

        private void cancelAckTimeout() {
            reactor.core.Disposable task = ackTimeoutTask;
            if (task != null) {
                task.dispose();
            }
        }
    }
}
