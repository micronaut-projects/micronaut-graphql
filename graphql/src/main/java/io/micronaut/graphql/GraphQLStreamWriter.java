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
package io.micronaut.graphql;

import graphql.ExecutionResult;
import graphql.incremental.DelayedIncrementalPartialResult;
import graphql.incremental.IncrementalExecutionResult;
import io.micronaut.core.annotation.Internal;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.sse.Event;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Collection;
import java.util.Map;

import static io.micronaut.graphql.GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON_TYPE;
import static io.micronaut.http.MediaType.APPLICATION_JSON_TYPE;

/**
 * Formats GraphQL over Server-Sent Events responses and negotiates {@code text/event-stream}.
 *
 * @since 6.0.0
 */
@Internal
final class GraphQLStreamWriter {

    private static final Logger LOG = LoggerFactory.getLogger(GraphQLStreamWriter.class);

    private final GraphQLJsonSerializer graphQLJsonSerializer;
    private final GraphQLExecutionConfiguration executionConfiguration;

    GraphQLStreamWriter(GraphQLJsonSerializer graphQLJsonSerializer, GraphQLExecutionConfiguration executionConfiguration) {
        this.graphQLJsonSerializer = graphQLJsonSerializer;
        this.executionConfiguration = executionConfiguration;
    }

    /**
     * Whether the client asks for a stream of server-sent events: its {@code Accept} header names
     * {@code text/event-stream} itself, not through a wildcard, and gives it at least the quality
     * of the JSON media types.
     */
    static boolean prefersEventStream(HttpRequest<?> httpRequest) {
        Collection<MediaType> accept;
        try {
            accept = httpRequest.accept();
        } catch (IllegalArgumentException e) {
            throw new GraphQLRequestException(HttpStatus.BAD_REQUEST, "Invalid Accept header");
        }
        BigDecimal eventStream = BigDecimal.ZERO;
        for (MediaType range : accept) {
            if (range.getName().equalsIgnoreCase(MediaType.TEXT_EVENT_STREAM)) {
                // the best of the ranges that name it, as for the JSON media types
                eventStream = eventStream.max(GraphQLMediaTypeNegotiator.parseQuality(range));
            }
        }
        return eventStream.signum() > 0
                && eventStream.compareTo(GraphQLMediaTypeNegotiator.quality(accept, APPLICATION_GRAPHQL_RESPONSE_JSON_TYPE)) >= 0
                && eventStream.compareTo(GraphQLMediaTypeNegotiator.quality(accept, APPLICATION_JSON_TYPE)) >= 0;
    }

    Flux<Event<String>> events(ExecutionResult result, @Nullable Duration keepAlive) {
        Flux<Map<String, Object>> results = results(result);
        Flux<Event<String>> events = results
                .map(next -> next(graphQLJsonSerializer.serialize(next)))
                .onErrorResume(e -> {
                    LOG.error("Error streaming GraphQL results: {}", e.getMessage(), e);
                    return Mono.just(next(graphQLJsonSerializer.serialize(
                            GraphQLHttpStatusMapper.errors(executionConfiguration.getErrors().getDefaultMessage()))));
                })
                // the empty data field of a complete event is written as "data:", without which a
                // client would not dispatch the event
                .concatWith(Mono.fromSupplier(() -> Event.of("").name("complete")));
        if (keepAlive == null || keepAlive.isZero() || keepAlive.isNegative()) {
            return events;
        }
        return Flux.defer(() -> {
            Sinks.Empty<Void> done = Sinks.empty();
            return events
                    .doFinally(signal -> done.tryEmitEmpty())
                    .mergeWith(Flux.interval(keepAlive, keepAlive)
                            // a client that reads slowly misses heartbeats rather than results
                            .onBackpressureDrop()
                            .map(tick -> keepAliveComment())
                            .takeUntilOther(done.asMono()));
        });
    }

    static Flux<Map<String, Object>> results(ExecutionResult result) {
        if (result instanceof IncrementalExecutionResult incremental) {
            return IncrementalResults.stream(incremental, IncrementalExecutionResult::toSpecification,
                    DelayedIncrementalPartialResult::toSpecification);
        }
        if (result.getData() instanceof Publisher<?> publisher) {
            return Flux.from(publisher).map(item -> ((ExecutionResult) item).toSpecification());
        }
        return Flux.just(result.toSpecification());
    }

    private static Event<String> next(String json) {
        return Event.of(json).name("next");
    }

    /**
     * A comment that a client ignores, written without a data field, since an event with data,
     * even empty data, is dispatched.
     */
    private static Event<String> keepAliveComment() {
        return Event.of(Event.of("").comment("keep-alive"), (String) null);
    }
}
