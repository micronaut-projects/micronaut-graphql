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
    public static final String PREFIX = "micronaut.graphql.client";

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

    private Duration connectionAckTimeout = DEFAULT_CONNECTION_ACK_TIMEOUT;
    private int maxEventSize = DEFAULT_MAX_EVENT_SIZE;
    private int maxBufferedEvents = DEFAULT_MAX_BUFFERED_EVENTS;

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
     * subscription. Default 16 MiB.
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

    private static int positive(String property, int value) {
        if (value < 1) {
            throw new IllegalArgumentException(PREFIX + "." + property + " must be positive: " + value);
        }
        return value;
    }
}
