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
import io.micronaut.core.io.buffer.ByteArrayBufferFactory;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.client.GraphQLClientConfiguration;
import io.micronaut.http.ByteBodyHttpResponse;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.body.ByteBody;
import io.micronaut.http.body.ByteBodyFactory;
import io.micronaut.http.body.CloseableAvailableByteBody;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.RawHttpClient;
import io.micronaut.http.client.RawRequestOptions;
import io.micronaut.http.client.sse.EventStreamDecoder;
import io.micronaut.http.client.exceptions.HttpClientException;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.http.exceptions.ContentLengthExceededException;
import io.micronaut.http.form.MalformedMultipartException;
import io.micronaut.http.form.MultipartReader;
import io.micronaut.http.sse.Event;
import io.micronaut.http.uri.UriBuilder;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SynchronousSink;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Sends GraphQL requests with an HTTP client, as the GraphQL over HTTP specification describes:
 * a {@code POST} of a JSON body, whose response is {@code application/graphql-response+json}, or
 * {@code application/json}. A subscription is sent the same way, and its responses read from a
 * stream of server-sent events: a {@code next} event for each, and a {@code complete} event at
 * the end, with or without data, and without which the stream was cut off, and fails.
 *
 * <p>The body of a response with an error status is read when it is a GraphQL response with
 * errors, as a server answers a request that it did not execute. Any other response fails with
 * an {@link HttpClientResponseException}, as does a successful response whose body is not a
 * GraphQL response, an object with data or errors.</p>
 *
 * @since 6.0.0
 */
@Internal
public final class HttpGraphQLClientTransport {

    private static final Argument<JsonNode> RESPONSE = Argument.of(JsonNode.class);
    private static final Argument<byte[]> BYTES = Argument.of(byte[].class);
    /**
     * Reads a multipart response, which {@link MultipartReader} reads blocking, on a virtual
     * thread of its own.
     */
    private static final Scheduler MULTIPART_READER = Schedulers.fromExecutor(
        task -> Thread.ofVirtual().name("graphql-client-multipart").start(task), true);
    private static final ByteBodyFactory BODIES = ByteBodyFactory.createDefault(ByteArrayBufferFactory.INSTANCE);
    private static final MediaType GRAPHQL_RESPONSE = MediaType.of(GraphQLResponses.APPLICATION_GRAPHQL_RESPONSE_JSON);
    private static final MediaType MULTIPART_MIXED = MediaType.of("multipart/mixed");
    private static final MediaType MULTIPART_MIXED_DEFER = MediaType.of("multipart/mixed;deferSpec=20220824");

    private final HttpClient client;
    private final String path;
    private final JsonMapper jsonMapper;
    private final int maxEventSize;
    private final RawRequestOptions subscriptionOptions;

    /**
     * @param client     the client
     * @param path       the path of the GraphQL endpoint, such as {@code /graphql}
     * @param jsonMapper writes the requests and reads the responses
     */
    public HttpGraphQLClientTransport(HttpClient client, String path, JsonMapper jsonMapper) {
        this(client, path, jsonMapper, GraphQLClientConfiguration.DEFAULT_MAX_EVENT_SIZE,
            GraphQLClientConfiguration.DEFAULT_SSE_IDLE_TIMEOUT);
    }

    /**
     * @param client         the client
     * @param path           the path of the GraphQL endpoint, such as {@code /graphql}
     * @param jsonMapper     writes the requests and reads the responses
     * @param maxEventSize   the most bytes of a server-sent event of a subscription
     * @param sseIdleTimeout how long a subscription may receive nothing before it fails
     */
    public HttpGraphQLClientTransport(HttpClient client, String path, JsonMapper jsonMapper, int maxEventSize,
                                      Duration sseIdleTimeout) {
        this.client = client;
        this.path = path;
        this.jsonMapper = jsonMapper;
        this.maxEventSize = maxEventSize;
        this.subscriptionOptions = RawRequestOptions.builder()
            .readIdleTimeout(sseIdleTimeout)
            .closeOnDiscard(true)
            .build();
    }

    /**
     * Runs a query or a mutation.
     *
     * @param request the request
     * @return the response, as the specification defines it
     */
    public Mono<JsonNode> execute(GraphQLClientRequest request) {
        return execute(request, r -> { });
    }

    /**
     * Runs a query or a mutation.
     *
     * @param request   the request
     * @param customize customizes the HTTP request, such as with headers
     * @return the response, as the specification defines it
     */
    public Mono<JsonNode> execute(GraphQLClientRequest request, Consumer<MutableHttpRequest<?>> customize) {
        return execute(request, customize, false);
    }

    /**
     * Runs a query or a mutation using HTTP {@code POST} or {@code GET}.
     *
     * @param request   the request
     * @param customize customizes the HTTP request, such as with headers
     * @param useGet    whether to issue an HTTP {@code GET} request (queries only)
     * @return the response, as the specification defines it
     */
    public Mono<JsonNode> execute(GraphQLClientRequest request, Consumer<MutableHttpRequest<?>> customize, boolean useGet) {
        return Mono.defer(() -> {
            // the body is written with the transport's mapper, not the HTTP client's, so that the
            // variables are written as the mapper writes them
            MutableHttpRequest<?> httpRequest = useGet
                ? HttpRequest.GET(getUri(request))
                : HttpRequest.POST(path, write(request.toBody())).contentType(MediaType.APPLICATION_JSON_TYPE);
            httpRequest.accept(GRAPHQL_RESPONSE, MediaType.APPLICATION_JSON_TYPE);
            customize.accept(httpRequest);
            // the body is read as bytes, which any HTTP client reads whatever the media type, and
            // parsed here: no reader of application/graphql-response+json is needed
            return Mono.from(client.exchange(httpRequest, BYTES, BYTES))
                .<JsonNode>handle((response, sink) -> {
                    JsonNode body = response.getBody().map(this::readOrNull).orElse(null);
                    if (GraphQLResponses.isResponse(body)) {
                        sink.next(body);
                    } else {
                        sink.error(GraphQLResponses.notGraphQL(response, null));
                    }
                })
                .onErrorResume(HttpClientResponseException.class, e -> e.getResponse().getBody(BYTES)
                    .map(this::readOrNull)
                    .filter(GraphQLResponses::isErrorResponse)
                    .map(Mono::just)
                    .orElseGet(() -> Mono.error(GraphQLResponses.notGraphQL(e.getResponse(), e))));
        });
    }

    /**
     * Runs a query expecting incremental delivery ({@code @defer}/{@code @stream}) or a standard single response.
     * Emits progressively merged response snapshots as chunks arrive.
     *
     * @param request   the request
     * @param customize customizes the HTTP request, such as with headers
     * @param useGet    whether to issue an HTTP {@code GET} request
     * @return progressively enriched GraphQL response snapshots
     */
    public Flux<JsonNode> executeIncremental(GraphQLClientRequest request, Consumer<MutableHttpRequest<?>> customize, boolean useGet) {
        if (!(client instanceof RawHttpClient rawClient)) {
            return Flux.from(execute(request, customize, useGet));
        }
        return Flux.defer(() -> {
            MutableHttpRequest<?> httpRequest;
            CloseableByteBody bodyPayload;
            if (useGet) {
                httpRequest = HttpRequest.GET(getUri(request));
                bodyPayload = BODIES.createEmpty();
            } else {
                bodyPayload = BODIES.adapt(write(request.toBody()));
                httpRequest = HttpRequest.POST(path, null).contentType(MediaType.APPLICATION_JSON_TYPE);
            }
            httpRequest.accept(MULTIPART_MIXED_DEFER, MediaType.TEXT_EVENT_STREAM_TYPE, GRAPHQL_RESPONSE, MediaType.APPLICATION_JSON_TYPE);
            customize.accept(httpRequest);
            Map<String, Object> accumulated = new LinkedHashMap<>();
            Publisher<? extends HttpResponse<?>> exchange;
            try {
                exchange = rawClient.exchange(httpRequest, bodyPayload, null);
            } catch (RuntimeException | Error e) {
                bodyPayload.close();
                throw e;
            }
            return Flux.from(exchange)
                .concatMap(response -> incrementalResults(response, accumulated));
        });
    }

    /**
     * Writes what a request sends. An error that the type of a variable throws is given as an
     * exception, as Reactor throws some, such as a {@link LinkageError}, to the source rather than
     * to the subscriber, which would wait forever.
     */
    private byte[] write(Object value) {
        try {
            return jsonMapper.writeValueAsBytes(value);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (Error e) {
            throw new IllegalStateException("The GraphQL request cannot be written", e);
        }
    }

    private URI getUri(GraphQLClientRequest request) {
        UriBuilder builder = UriBuilder.of(path);
        if (request.document() != null) {
            builder.queryParam("query", request.document());
        }
        if (request.operationName() != null) {
            builder.queryParam("operationName", request.operationName());
        }
        if (!request.variables().isEmpty()) {
            builder.queryParam("variables", new String(write(request.variables()), StandardCharsets.UTF_8));
        }
        if (!request.extensions().isEmpty()) {
            builder.queryParam("extensions", new String(write(request.extensions()), StandardCharsets.UTF_8));
        }
        return builder.build();
    }

    /**
     * Runs a subscription.
     *
     * @param request the request
     * @return each response, as the specification defines it
     */
    public Flux<JsonNode> executeSubscription(GraphQLClientRequest request) {
        return executeSubscription(request, r -> { });
    }

    /**
     * Runs a subscription.
     *
     * @param request   the request
     * @param customize customizes the HTTP request, such as with headers
     * @return each response, as the specification defines it
     */
    public Flux<JsonNode> executeSubscription(GraphQLClientRequest request, Consumer<MutableHttpRequest<?>> customize) {
        if (!(client instanceof RawHttpClient rawClient)) {
            return Flux.error(new UnsupportedOperationException("The HTTP client cannot stream a response: " + client));
        }
        return Flux.defer(() -> {
            byte[] json = write(request.toBody());
            MutableHttpRequest<?> httpRequest = HttpRequest.POST(path, null)
                .contentType(MediaType.APPLICATION_JSON_TYPE)
                .accept(MediaType.TEXT_EVENT_STREAM_TYPE, GRAPHQL_RESPONSE);
            customize.accept(httpRequest);
            // a raw exchange gives the response whatever its status, so that the body of an error
            // response is read from the one request that was sent
            return Flux.from(exchangeSubscription(rawClient, httpRequest, json))
                .concatMap(this::results);
        });
    }

    private Publisher<? extends HttpResponse<?>> exchangeSubscription(RawHttpClient rawClient, HttpRequest<?> httpRequest, byte[] json) {
        try {
            return rawClient.exchange(httpRequest, BODIES.adapt(json), null, subscriptionOptions);
        } catch (UnsupportedOperationException e) {
            // a raw client that supports no options, which closed the body: its read timeout applies
            return rawClient.exchange(httpRequest, BODIES.adapt(json), null);
        }
    }

    private Publisher<JsonNode> results(HttpResponse<?> response) {
        if (!(response instanceof ByteBodyHttpResponse<?> bodyResponse)) {
            return Flux.error(new IllegalStateException("The response has no body to read: " + response));
        }
        ByteBody body = bodyResponse.byteBody();
        boolean stream = response.getContentType().map(MediaType.TEXT_EVENT_STREAM_TYPE::matches).orElse(false);
        if (stream && response.getStatus().getCode() < 300) {
            return events(body)
                .map(data -> read(data, false))
                .doFinally(signal -> bodyResponse.close());
        }
        return singleJsonResult(response, bodyResponse, body, false);
    }

    private Publisher<JsonNode> incrementalResults(HttpResponse<?> response, Map<String, Object> accumulated) {
        if (!(response instanceof ByteBodyHttpResponse<?> bodyResponse)) {
            return Flux.error(new IllegalStateException("The response has no body to read: " + response));
        }
        ByteBody body = bodyResponse.byteBody();
        Optional<MediaType> contentType = response.getContentType();
        if (response.getStatus().getCode() < 300 && contentType.isPresent()) {
            MediaType mediaType = contentType.get();
            if (MediaType.TEXT_EVENT_STREAM_TYPE.matches(mediaType)) {
                return complete(events(body)
                    .map(data -> read(data, true))
                    // the last payload ends the response, also of a server that sends no complete event
                    .takeUntil(GraphQLResponses::isLast))
                    .map(chunk -> merge(chunk, accumulated))
                    .doFinally(signal -> bodyResponse.close());
            }
            if (MULTIPART_MIXED.matches(mediaType)) {
                String boundary = mediaType.getParameters().get("boundary").orElse("");
                if (!boundary.isEmpty()) {
                    return complete(parts(body, boundary)
                        .map(payload -> read(payload, true)))
                        .map(chunk -> merge(chunk, accumulated))
                        .doFinally(signal -> bodyResponse.close());
                }
            }
        }
        return singleJsonResult(response, bodyResponse, body, response.getStatus().getCode() < 300);
    }

    /**
     * Fails a response that ends, even properly, before its last payload, as fields or items are
     * missing from what its payloads gave. Once one is delivered incrementally, only a payload that
     * says that no other follows is the last; before, a response is whole as it is.
     */
    private static Flux<JsonNode> complete(Flux<JsonNode> payloads) {
        return Flux.defer(() -> {
            AtomicBoolean incremental = new AtomicBoolean();
            AtomicBoolean complete = new AtomicBoolean();
            return payloads
                .doOnNext(payload -> {
                    if (GraphQLResponses.isIncrementalResponse(payload)) {
                        incremental.set(true);
                    }
                    complete.set(!incremental.get() || GraphQLResponses.isLast(payload));
                })
                .concatWith(Mono.defer(() -> complete.get() ? Mono.empty() : Mono.error(new IllegalStateException(
                    "The incremental GraphQL response ended before its last payload, the one with a hasNext of false"))));
        });
    }

    /**
     * @param body the body of an event stream
     * @return the data of each {@code next} event, up to the {@code complete} event, with or
     * without data; it fails if the body ends before
     */
    private Flux<String> events(ByteBody body) {
        EventStreamDecoder decoder = new EventStreamDecoder(maxEventSize);
        CompleteEventScanner scanner = new CompleteEventScanner();
        return Flux.from(body.toByteArrayPublisher())
            .concatMapIterable(chunk -> decode(decoder, scanner, chunk))
            .concatWith(Mono.error(() -> new IllegalStateException(
                "The event stream of the GraphQL response ended before its complete event")))
            .takeWhile(event -> !CompleteEventScanner.COMPLETE.equals(event.getName()))
            .filter(event -> "next".equals(event.getName()))
            .map(event -> new String(event.getData(), StandardCharsets.UTF_8));
    }

    private List<Event<byte[]>> decode(EventStreamDecoder decoder, CompleteEventScanner scanner, byte[] chunk) {
        int end = scanner.scan(chunk);
        try {
            if (end < 0) {
                return decoder.decode(chunk);
            }
            // the decoder drops an event without data, and nothing counts after this one
            List<Event<byte[]>> events = new ArrayList<>(decoder.decode(chunk, 0, end));
            events.add(Event.of(new byte[0]).name(CompleteEventScanner.COMPLETE));
            return events;
        } catch (io.micronaut.http.client.exceptions.ContentLengthExceededException e) {
            throw new IllegalStateException("A server-sent event of the GraphQL subscription is longer than " + maxEventSize
                + " bytes, the maximum that graphql.client.max-event-size sets", e);
        }
    }

    /**
     * @param body     the body of a {@code multipart/mixed} response
     * @param boundary its boundary
     * @return the body of each part, as it is complete
     */
    private Flux<String> parts(ByteBody body, String boundary) {
        // a part may be as large as an event, and there may be any number of them
        MultipartReader.Limits limits = new MultipartReader.Limits(-1, maxEventSize, maxEventSize, -1);
        return Flux.<String, MultipartReader>using(
                () -> MultipartReader.of(body.toInputStream(), boundary, limits),
                reader -> Flux.generate(sink -> nextPart(reader, sink)),
                reader -> {
                    try {
                        reader.close();
                    } catch (IOException e) {
                        // the response is closed as well, whatever the reader leaves
                    }
                })
            .subscribeOn(MULTIPART_READER);
    }

    private void nextPart(MultipartReader reader, SynchronousSink<String> sink) {
        try {
            MultipartReader.Part part = reader.next();
            if (part == null) {
                sink.complete();
                return;
            }
            try (InputStream content = part.body()) {
                sink.next(new String(content.readAllBytes(), StandardCharsets.UTF_8));
            }
        } catch (ContentLengthExceededException e) {
            sink.error(new IllegalStateException("An incremental GraphQL multipart part exceeds " + maxEventSize
                + " bytes, the maximum that graphql.client.max-event-size sets", e));
        } catch (MalformedMultipartException e) {
            // such as a response that ends within a part, before its closing delimiter; describes the
            // response, rather than quoting it as the error of the reader does
            sink.error(new IllegalStateException("The incremental GraphQL multipart response is malformed: it ends early,"
                + " or has a delimiter or a header that is not valid"));
        } catch (IOException e) {
            // the stream of the body wraps the failure of the HTTP client, such as a read timeout
            sink.error(e.getCause() instanceof HttpClientException failure ? failure : new UncheckedIOException(e));
        }
    }

    private Mono<JsonNode> singleJsonResult(HttpResponse<?> response,
                                            ByteBodyHttpResponse<?> bodyResponse,
                                            ByteBody body,
                                            boolean acceptRegularResponse) {
        // a request that the server did not execute, answered with a JSON response: its errors are
        // the only result, as long as it is a GraphQL response
        return Mono.fromCompletionStage(body::buffer)
            .map(buffered -> {
                try (CloseableAvailableByteBody bytes = buffered) {
                    return bytes.toByteArray();
                }
            })
            .<JsonNode>handle((bytes, sink) -> {
                JsonNode result = bytes.length == 0 ? null : readOrNull(bytes);
                boolean valid = acceptRegularResponse ? GraphQLResponses.isResponse(result) : GraphQLResponses.isErrorResponse(result);
                if (valid && result != null) {
                    sink.next(result);
                } else {
                    sink.error(GraphQLResponses.notGraphQL(response, null));
                }
            })
            .doFinally(signal -> bodyResponse.close());
    }

    private JsonNode merge(JsonNode chunk, Map<String, Object> accumulated) {
        if (!GraphQLResponses.isIncrementalResponse(chunk) && accumulated.isEmpty()) {
            return chunk;
        }
        return GraphQLResponses.mergeIncremental(jsonMapper, accumulated, chunk);
    }

    private JsonNode read(String json, boolean incremental) {
        String what = incremental ? "A payload of the incremental GraphQL response" : "An event of the GraphQL subscription";
        @Nullable JsonNode response;
        try {
            response = jsonMapper.readValue(json, RESPONSE);
        } catch (IOException | RuntimeException e) {
            // describes the payload, rather than quoting it as the error of the parser does
            throw new IllegalStateException(what + " is not JSON");
        }
        if (response == null
            || (incremental ? !GraphQLResponses.isIncrementalPayload(response) : !GraphQLResponses.isResponse(response))) {
            throw new IllegalStateException(what + " is not a GraphQL response: " + GraphQLResponses.REQUIREMENTS);
        }
        return response;
    }

    private @Nullable JsonNode readOrNull(byte[] json) {
        if (json.length == 0) {
            return null;
        }
        try {
            return jsonMapper.readValue(json, RESPONSE);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
