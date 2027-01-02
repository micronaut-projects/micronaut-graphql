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
import io.micronaut.core.propagation.PropagatedContext;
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
     * How much the client wants a stream of server-sent events. It wants one if its
     * {@code Accept} header names {@code text/event-stream} itself, not through a wildcard: it
     * {@link EventStreamPreference#PREFERRED prefers} it if it gives it a higher quality than the
     * JSON media types, {@link EventStreamPreference#EQUAL accepts it equally} if it gives it
     * the same quality as the better of them, and {@link EventStreamPreference#ACCEPTED accepts it}
     * if it gives it a lower, but positive, quality.
     */
    static EventStreamPreference eventStreamPreference(HttpRequest<?> httpRequest) {
        Collection<MediaType> accept = accept(httpRequest);
        BigDecimal eventStream = eventStreamQuality(accept);
        if (eventStream.signum() <= 0) {
            return EventStreamPreference.NONE;
        }
        BigDecimal json = GraphQLMediaTypeNegotiator.quality(accept, APPLICATION_GRAPHQL_RESPONSE_JSON_TYPE)
                .max(GraphQLMediaTypeNegotiator.quality(accept, APPLICATION_JSON_TYPE));
        int comparison = eventStream.compareTo(json);
        if (comparison > 0) {
            return EventStreamPreference.PREFERRED;
        }
        return comparison == 0 ? EventStreamPreference.EQUAL : EventStreamPreference.ACCEPTED;
    }

    /**
     * @return the quality that the {@code Accept} header of a request gives
     * {@code text/event-stream} itself, not through a wildcard, or zero
     */
    static BigDecimal eventStreamQuality(HttpRequest<?> httpRequest) {
        return eventStreamQuality(accept(httpRequest));
    }

    private static BigDecimal eventStreamQuality(Collection<MediaType> accept) {
        return GraphQLMediaTypeNegotiator.namedQuality(accept, MediaType.TEXT_EVENT_STREAM_TYPE);
    }

    private static Collection<MediaType> accept(HttpRequest<?> httpRequest) {
        try {
            return httpRequest.accept();
        } catch (IllegalArgumentException e) {
            throw new GraphQLRequestException(HttpStatus.BAD_REQUEST, "Invalid Accept header");
        }
    }

    /**
     * @param result    the result of an operation, called in the context of its request, in which
     *                  each of its events is written, on whatever thread gives it
     * @param keepAlive the time between two comments that keep the stream alive, if any are sent
     * @return the events of the stream
     */
    Flux<Event<String>> events(ExecutionResult result, @Nullable Duration keepAlive) {
        PropagatedContext context = PropagatedContext.getOrEmpty();
        boolean streaming = result.getData() instanceof Publisher;
        Flux<Event<String>> events = results(result)
                .map(next -> StreamErrors.signalled(context, () -> next(graphQLJsonSerializer.serialize(next))))
                .onErrorResume(e -> Mono.just(StreamErrors.signalled(context, () -> failed(e))));
        if (streaming) {
            // the server writes the status and the headers with the first element, and notices only
            // then that the client went away, so a source that is still quiet would not be cancelled
            events = events.startWith(keepAliveComment());
        }
        if (keepAlive != null && keepAlive.isPositive() && (streaming || hasPayloads(result))) {
            events = keepAlive(events, keepAlive);
        }
        // the empty data field of a complete event is written as "data:", without which a
        // client would not dispatch the event; appended after keep-alive merge so no heartbeat
        // can follow complete
        return events.concatWith(Mono.fromSupplier(() -> Event.of("").name("complete")));
    }

    /**
     * @return whether more follows the initial result, such as fragments that are still fetched
     */
    private static boolean hasPayloads(ExecutionResult result) {
        return result instanceof IncrementalExecutionResult incremental && incremental.getIncrementalItemPublisher() != null;
    }

    /**
     * @return the events, with a comment at each interval until they end
     */
    private static Flux<Event<String>> keepAlive(Flux<Event<String>> events, Duration interval) {
        return Flux.defer(() -> {
            Sinks.Empty<Void> done = Sinks.empty();
            return events
                    .doFinally(signal -> done.tryEmitEmpty())
                    .mergeWith(Flux.interval(interval, interval)
                            // a client that reads slowly misses heartbeats rather than results
                            .onBackpressureDrop()
                            .map(tick -> keepAliveComment())
                            .takeUntilOther(done.asMono()));
        });
    }

    /**
     * @param result the result of an operation, called in the context of its request, in which each
     *               of its events is converted, on whatever thread gives it
     * @return the results of the operation, as they are written
     */
    static Flux<Map<String, Object>> results(ExecutionResult result) {
        if (result instanceof IncrementalExecutionResult incremental) {
            return IncrementalResults.stream(incremental, IncrementalExecutionResult::toSpecification,
                    DelayedIncrementalPartialResult::toSpecification);
        }
        if (result.getData() instanceof Publisher<?> publisher) {
            PropagatedContext context = PropagatedContext.getOrEmpty();
            return Flux.from(publisher).map(item -> StreamErrors.signalled(context, () -> ((ExecutionResult) item).toSpecification()));
        }
        return Flux.just(result.toSpecification());
    }

    private Event<String> failed(Throwable e) {
        LOG.error("Error streaming GraphQL results: {}", e.getMessage(), e);
        return next(graphQLJsonSerializer.serialize(
                GraphQLHttpStatusMapper.errors(executionConfiguration.getErrors().getDefaultMessage())));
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

    /**
     * How much a client wants a stream of server-sent events, compared to a JSON response.
     */
    enum EventStreamPreference {
        /**
         * The client prefers a JSON response, or does not name {@code text/event-stream}.
         */
        NONE,
        /**
         * The client accepts a stream, but prefers a JSON response: it gets a stream only for the
         * incremental results of an operation that defers fragments, which a JSON response cannot
         * carry, if it does not prefer {@code multipart/mixed} for them.
         */
        ACCEPTED,
        /**
         * The client accepts a stream as well as a JSON response: it gets a stream for a
         * subscription, which a JSON response cannot carry, and for the incremental results of an
         * operation that defers fragments, if it does not prefer {@code multipart/mixed} for them.
         */
        EQUAL,
        /**
         * The client prefers a stream.
         */
        PREFERRED
    }
}
