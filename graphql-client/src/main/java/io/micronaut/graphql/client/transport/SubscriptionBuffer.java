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
import reactor.core.Exceptions;
import reactor.core.publisher.Flux;

/**
 * Bounds the events of a subscription that are buffered for a subscriber that has not requested
 * them, for a transport that gives them as the service sends them, such as a WebSocket.
 *
 * @since 6.0.0
 */
@Internal
public final class SubscriptionBuffer {

    private SubscriptionBuffer() {
    }

    /**
     * Requests the events as they come, and buffers those that the subscriber has not requested,
     * up to a maximum: one more cancels the events, and fails the subscription once the subscriber
     * has taken those that were buffered.
     *
     * @param events            the events, which are given as the service sends them
     * @param maxBufferedEvents the most events buffered
     * @param <T>               the type of the events
     * @return the events, bounded
     */
    public static <T> Flux<T> bound(Flux<T> events, int maxBufferedEvents) {
        return events.onBackpressureBuffer(maxBufferedEvents)
            .onErrorMap(Exceptions::isOverflow, e -> new IllegalStateException("The subscriber of the GraphQL subscription fell more"
                + " than " + maxBufferedEvents + " events behind the service, the maximum that"
                + " micronaut.graphql.client.max-buffered-events sets", e));
    }
}
