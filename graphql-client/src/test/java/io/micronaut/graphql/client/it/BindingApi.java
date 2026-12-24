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
package io.micronaut.graphql.client.it;

import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.sse.Event;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;

import java.util.Map;

/**
 * Answers with the values of the {@code X-Binding} headers that the client filters added.
 */
@Requires(property = "spec.name", value = "GraphQLClientBindingSpec")
@Controller("/bindings")
class BindingApi {

    @Post("/graphql")
    Map<String, Object> seen(HttpRequest<?> request) {
        return Map.of("data", Map.of("seen", String.join(",", request.getHeaders().getAll("X-Binding").stream().sorted().toList())));
    }

    @Post("/elsewhere/graphql")
    Map<String, Object> elsewhere(HttpRequest<?> request) {
        return Map.of("data", Map.of("seen", "elsewhere " + String.join(",", request.getHeaders().getAll("X-Binding"))));
    }

    @Post(value = "/sse", produces = MediaType.TEXT_EVENT_STREAM)
    Publisher<Event<Map<String, Object>>> events(HttpRequest<?> request) {
        return Flux.just(Event.of(seen(request)).name("next"), Event.of(Map.<String, Object>of()).name("complete"));
    }

    @ExecuteOn(TaskExecutors.BLOCKING)
    @Post("/slow")
    Map<String, Object> slow() throws InterruptedException {
        Thread.sleep(1500);
        return Map.of("data", Map.of("seen", "slow"));
    }
}
