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
package example.security;

import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.Subscription;
import jakarta.annotation.security.RolesAllowed;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Sinks;

/**
 * Alerts for administrators, sent by the application while they are subscribed.
 */
@GraphQLApi
public class AlertApi {

    private final Sinks.Many<Integer> alerts = Sinks.many().multicast().directBestEffort();

    @Subscription
    @RolesAllowed("ADMIN")
    public Publisher<Integer> alerts() {
        // the sink drops an event that the subscriber has not asked for yet
        return alerts.asFlux().onBackpressureBuffer();
    }

    /**
     * Sends an alert to the subscribers.
     *
     * @param level the level of the alert
     */
    void send(int level) {
        alerts.tryEmitNext(level);
    }

    /**
     * @return the number of subscribers
     */
    int subscribers() {
        return alerts.currentSubscriberCount();
    }
}
