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
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.client.annotation.GraphQLClient;
import io.micronaut.graphql.client.annotation.GraphQLOperation;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.annotation.ClientFilter;
import io.micronaut.http.annotation.RequestFilter;
import io.micronaut.http.annotation.ResponseFilter;
import io.micronaut.serde.Decoder;
import io.micronaut.serde.Deserializer;
import io.micronaut.serde.Encoder;
import io.micronaut.serde.Serializer;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.concurrent.CompletionStage;

/**
 * A client of canned responses whose values cannot be read, and whose variables cannot be written:
 * their types throw a {@link LinkageError}, which Reactor throws rather than signals.
 */
@GraphQLClient(value = "/", path = "/canned", webSocketPath = "/canned-ws", schema = "")
public interface FailingClient {

    @GraphQLOperation("query ($kind: String!) { value }")
    @Nullable Unreadable blocking(String kind);

    @GraphQLOperation("query ($kind: String!) { value }")
    CompletionStage<Unreadable> stage(String kind);

    @GraphQLOperation("query ($kind: String!) { value }")
    Mono<Unreadable> mono(String kind);

    @GraphQLOperation("query ($kind: String!) { value }")
    Flux<Unreadable> flux(String kind);

    @GraphQLOperation("query ($kind: String!) { id title ... @defer { detail } }")
    Flux<Unreadable> deferred(String kind);

    @GraphQLOperation("subscription ($kind: String!) { value }")
    Flux<Unreadable> events(String kind);

    @GraphQLOperation("query ($kind: String!, $input: Input) { value }")
    Mono<String> post(String kind, Unwritable input);

    @GraphQLOperation(value = "query ($kind: String!, $input: Input) { value }", useGet = true)
    Mono<String> get(String kind, Unwritable input);

    @GraphQLOperation("query ($kind: String!, $input: Input) { id title ... @defer { detail } }")
    Flux<CannedClient.DeferredBook> defer(String kind, Unwritable input);

    /**
     * Its subscriptions run over server-sent events.
     */
    @GraphQLClient(value = "/", path = "/canned", schema = "", subscriptionTransport = GraphQLClient.SubscriptionTransport.SSE)
    interface Sse {

        @GraphQLOperation("subscription ($kind: String!) { value }")
        Flux<Unreadable> events(String kind);

        @GraphQLOperation("subscription ($kind: String!, $input: Input) { value }")
        Flux<String> subscribe(String kind, Unwritable input);
    }

    /**
     * A value that cannot be read.
     */
    @Serdeable.Deserializable(using = UnreadableDeserializer.class)
    record Unreadable() {
    }

    /**
     * A value that cannot be written.
     */
    @Serdeable.Serializable(using = UnwritableSerializer.class)
    record Unwritable() {
    }

    /**
     * Fails each request of the HTTP client.
     */
    @ClientFilter("/**")
    @Requires(property = "spec.failing-filter", value = "request")
    class FailingRequestFilter {

        @RequestFilter
        void filter(MutableHttpRequest<?> request) {
            throw new NoClassDefFoundError("example/Missing");
        }
    }

    /**
     * Fails each response of the HTTP client.
     */
    @ClientFilter("/**")
    @Requires(property = "spec.failing-filter", value = "response")
    class FailingResponseFilter {

        @ResponseFilter
        void filter(HttpResponse<?> response) {
            throw new NoClassDefFoundError("example/Missing");
        }
    }

    /**
     * Fails to read a value.
     */
    @Singleton
    class UnreadableDeserializer implements Deserializer<Unreadable> {

        @Override
        public Unreadable deserialize(Decoder decoder, DecoderContext context, Argument<? super Unreadable> type) {
            throw new NoClassDefFoundError("example/Missing");
        }
    }

    /**
     * Fails to write a value.
     */
    @Singleton
    class UnwritableSerializer implements Serializer<Unwritable> {

        @Override
        public void serialize(Encoder encoder, EncoderContext context, Argument<? extends Unwritable> type, Unwritable value) {
            throw new NoClassDefFoundError("example/Missing");
        }
    }
}
