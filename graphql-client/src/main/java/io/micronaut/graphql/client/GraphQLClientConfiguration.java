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

import io.micronaut.context.annotation.ConfigurationProperties;
import org.jspecify.annotations.Nullable;

import java.time.Duration;

/**
 * The configuration of the GraphQL clients. The HTTP client of each service is configured as
 * any Micronaut HTTP client, under {@code micronaut.http.services.<id>}.
 *
 * @since 6.0.0
 */
@ConfigurationProperties(GraphQLClientConfiguration.PREFIX)
public class GraphQLClientConfiguration {

    /**
     * The prefix of the configuration.
     */
    public static final String PREFIX = "graphql.client";

    /**
     * The default time to wait for the {@code connection_ack} message of a
     * {@code graphql-transport-ws} connection.
     */
    public static final Duration DEFAULT_CONNECTION_ACK_TIMEOUT = Duration.ofSeconds(10);

    /**
     * The default maximum of bytes of a server-sent event: 16 MiB.
     */
    public static final int DEFAULT_MAX_EVENT_SIZE = 16 * 1024 * 1024;

    /**
     * The default maximum of events that a subscription over a WebSocket buffers for its subscriber.
     */
    public static final int DEFAULT_MAX_BUFFERED_EVENTS = 1024;

    /**
     * The default initial delay before attempting to reconnect a dropped WebSocket connection.
     */
    public static final Duration DEFAULT_WEBSOCKET_RECONNECT_DELAY = Duration.ofSeconds(1);

    private Duration connectionAckTimeout = DEFAULT_CONNECTION_ACK_TIMEOUT;
    private int maxEventSize = DEFAULT_MAX_EVENT_SIZE;
    private int maxBufferedEvents = DEFAULT_MAX_BUFFERED_EVENTS;
    private boolean useGetForQueries;
    private boolean automaticPersistedQueries;
    private @Nullable Duration webSocketKeepAlive;
    private int webSocketReconnectAttempts;
    private Duration webSocketReconnectDelay = DEFAULT_WEBSOCKET_RECONNECT_DELAY;

    /**
     * @return how long a subscription over a WebSocket waits for the service to acknowledge the
     * connection
     */
    public Duration getConnectionAckTimeout() {
        return connectionAckTimeout;
    }

    /**
     * How long a subscription over a WebSocket waits for the service to acknowledge the connection
     * with a {@code connection_ack} message. Default 10 seconds.
     *
     * @param connectionAckTimeout the time to wait
     */
    public void setConnectionAckTimeout(Duration connectionAckTimeout) {
        this.connectionAckTimeout = connectionAckTimeout;
    }

    /**
     * @return the most bytes of a server-sent event of a subscription
     */
    public int getMaxEventSize() {
        return maxEventSize;
    }

    /**
     * The most bytes of a server-sent event of a subscription over server-sent events: those of
     * all its lines, comments included, without their line breaks. A longer event fails the
     * subscription. It also bounds each part of a {@code multipart/mixed} incremental response:
     * its headers and body. Default 16 MiB.
     *
     * @param maxEventSize the most bytes of an event, at least 1
     */
    public void setMaxEventSize(int maxEventSize) {
        this.maxEventSize = positive("max-event-size", maxEventSize);
    }

    /**
     * @return the most events that a subscription over a WebSocket buffers
     */
    public int getMaxBufferedEvents() {
        return maxBufferedEvents;
    }

    /**
     * The most events that a subscription over a WebSocket buffers for a subscriber that has not
     * requested them, as a WebSocket gives the events of a subscription as the service sends them:
     * one more fails the subscription. Default 1024.
     *
     * @param maxBufferedEvents the most events buffered, at least 1
     */
    public void setMaxBufferedEvents(int maxBufferedEvents) {
        this.maxBufferedEvents = positive("max-buffered-events", maxBufferedEvents);
    }

    /**
     * @return whether queries default to HTTP {@code GET} instead of {@code POST}
     */
    public boolean isUseGetForQueries() {
        return useGetForQueries;
    }

    /**
     * Whether query operations default to HTTP {@code GET} instead of {@code POST}. Mutations
     * always use {@code POST}. Default {@code false}.
     *
     * @param useGetForQueries whether queries use HTTP {@code GET}
     */
    public void setUseGetForQueries(boolean useGetForQueries) {
        this.useGetForQueries = useGetForQueries;
    }

    /**
     * @return whether Automatic Persisted Queries (APQ) are enabled
     */
    public boolean isAutomaticPersistedQueries() {
        return automaticPersistedQueries;
    }

    /**
     * Whether Automatic Persisted Queries (APQ) are enabled for client operations. When enabled,
     * requests first send only the SHA-256 document hash and automatically register the document
     * if the server returns {@code PersistedQueryNotFound}. Default {@code false}.
     *
     * @param automaticPersistedQueries whether APQ is enabled
     */
    public void setAutomaticPersistedQueries(boolean automaticPersistedQueries) {
        this.automaticPersistedQueries = automaticPersistedQueries;
    }

    /**
     * @return the keep-alive ping interval for WebSocket connections, or null when disabled
     */
    public @Nullable Duration getWebSocketKeepAlive() {
        return webSocketKeepAlive;
    }

    /**
     * How often a multiplexed WebSocket connection sends a client {@code ping} message. Default
     * null (disabled).
     *
     * @param webSocketKeepAlive the ping interval, or null / zero to disable
     */
    public void setWebSocketKeepAlive(@Nullable Duration webSocketKeepAlive) {
        this.webSocketKeepAlive = webSocketKeepAlive;
    }

    /**
     * @return the maximum reconnect attempts after an unexpected WebSocket disconnect
     */
    public int getWebSocketReconnectAttempts() {
        return webSocketReconnectAttempts;
    }

    /**
     * Maximum number of reconnect attempts when an active WebSocket connection closes
     * unexpectedly. {@code 0} disables automatic reconnect. Default {@code 0}.
     *
     * @param webSocketReconnectAttempts non-negative attempt count
     */
    public void setWebSocketReconnectAttempts(int webSocketReconnectAttempts) {
        if (webSocketReconnectAttempts < 0) {
            throw new IllegalArgumentException(PREFIX + ".web-socket-reconnect-attempts must be non-negative: "
                + webSocketReconnectAttempts);
        }
        this.webSocketReconnectAttempts = webSocketReconnectAttempts;
    }

    /**
     * @return the delay before attempting a WebSocket reconnect
     */
    public Duration getWebSocketReconnectDelay() {
        return webSocketReconnectDelay;
    }

    /**
     * Delay before attempting a WebSocket reconnect after an unexpected disconnect. Default 1 second.
     *
     * @param webSocketReconnectDelay a positive duration
     */
    public void setWebSocketReconnectDelay(Duration webSocketReconnectDelay) {
        if (webSocketReconnectDelay.isZero() || webSocketReconnectDelay.isNegative()) {
            throw new IllegalArgumentException(PREFIX + ".web-socket-reconnect-delay must be positive: "
                + webSocketReconnectDelay);
        }
        this.webSocketReconnectDelay = webSocketReconnectDelay;
    }

    private static int positive(String property, int value) {
        if (value < 1) {
            throw new IllegalArgumentException(PREFIX + "." + property + " must be positive: " + value);
        }
        return value;
    }
}
