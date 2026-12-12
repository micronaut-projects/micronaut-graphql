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
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.RawHttpClient;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Sends GraphQL requests with an HTTP client, as the GraphQL over HTTP specification describes:
 * a {@code POST} of a JSON body, whose response is {@code application/graphql-response+json}, or
 * {@code application/json}. A subscription is sent the same way, and its responses read from a
 * stream of server-sent events: a {@code next} event for each, and a {@code complete} event at
 * the end.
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
    private static final ByteBodyFactory BODIES = ByteBodyFactory.createDefault(ByteArrayBufferFactory.INSTANCE);
    private static final MediaType GRAPHQL_RESPONSE = MediaType.of(GraphQLResponses.APPLICATION_GRAPHQL_RESPONSE_JSON);

    private final HttpClient client;
    private final String path;
    private final JsonMapper jsonMapper;
    private final int maxEventSize;

    /**
     * @param client     the client
     * @param path       the path of the GraphQL endpoint, such as {@code /graphql}
     * @param jsonMapper writes the requests and reads the events of subscriptions
     */
    public HttpGraphQLClientTransport(HttpClient client, String path, JsonMapper jsonMapper) {
        this(client, path, jsonMapper, GraphQLClientConfiguration.DEFAULT_MAX_EVENT_SIZE);
    }

    /**
     * @param client       the client
     * @param path         the path of the GraphQL endpoint, such as {@code /graphql}
     * @param jsonMapper   writes the requests and reads the events of subscriptions
     * @param maxEventSize the most bytes of a server-sent event of a subscription
     */
    public HttpGraphQLClientTransport(HttpClient client, String path, JsonMapper jsonMapper, int maxEventSize) {
        this.client = client;
        this.path = path;
        this.jsonMapper = jsonMapper;
        this.maxEventSize = maxEventSize;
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
        return Mono.defer(() -> {
            MutableHttpRequest<?> httpRequest = HttpRequest.POST(path, request.toBody())
                .contentType(MediaType.APPLICATION_JSON_TYPE)
                .accept(GRAPHQL_RESPONSE, MediaType.APPLICATION_JSON_TYPE);
            customize.accept(httpRequest);
            return Mono.from(client.exchange(httpRequest, RESPONSE, RESPONSE))
                .<JsonNode>handle((response, sink) -> {
                    JsonNode body = response.getBody().orElse(null);
                    if (GraphQLResponses.isResponse(body)) {
                        sink.next(body);
                    } else {
                        sink.error(GraphQLResponses.notGraphQL(response, null));
                    }
                })
                .onErrorResume(HttpClientResponseException.class, e -> e.getResponse().getBody(RESPONSE)
                    .filter(GraphQLResponses::isErrorResponse)
                    .map(Mono::just)
                    .orElseGet(() -> Mono.error(GraphQLResponses.notGraphQL(e.getResponse(), e))));
        });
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
            byte[] json;
            try {
                json = jsonMapper.writeValueAsBytes(request.toBody());
            } catch (IOException e) {
                return Flux.error(new UncheckedIOException(e));
            }
            MutableHttpRequest<?> httpRequest = HttpRequest.POST(path, null)
                .contentType(MediaType.APPLICATION_JSON_TYPE)
                .accept(MediaType.TEXT_EVENT_STREAM_TYPE, GRAPHQL_RESPONSE);
            customize.accept(httpRequest);
            // a raw exchange gives the response whatever its status, so that the body of an error
            // response is read from the one request that was sent
            return Flux.from(rawClient.exchange(httpRequest, BODIES.adapt(json), null))
                .concatMap(this::results);
        });
    }

    private Publisher<JsonNode> results(HttpResponse<?> response) {
        if (!(response instanceof ByteBodyHttpResponse<?> bodyResponse)) {
            return Flux.error(new IllegalStateException("The response has no body to read: " + response));
        }
        ByteBody body = bodyResponse.byteBody();
        boolean stream = response.getContentType().map(MediaType.TEXT_EVENT_STREAM_TYPE::matches).orElse(false);
        if (stream && response.getStatus().getCode() < 300) {
            ServerSentEventParser parser = new ServerSentEventParser(maxEventSize);
            return Flux.from(body.toByteArrayPublisher())
                .concatMapIterable(parser::feed)
                .takeWhile(event -> !"complete".equals(event.name()))
                .filter(event -> "next".equals(event.name()))
                .map(event -> read(event.data()))
                .doFinally(signal -> bodyResponse.close());
        }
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
                if (GraphQLResponses.isErrorResponse(result)) {
                    sink.next(result);
                } else {
                    sink.error(GraphQLResponses.notGraphQL(response, null));
                }
            })
            .doFinally(signal -> bodyResponse.close());
    }

    private JsonNode read(String json) {
        JsonNode response;
        try {
            response = jsonMapper.readValue(json, RESPONSE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (!GraphQLResponses.isResponse(response)) {
            throw new IllegalStateException("An event of the GraphQL subscription is not a GraphQL response: it has neither data nor"
                + " errors");
        }
        return response;
    }

    private @Nullable JsonNode readOrNull(byte[] json) {
        try {
            return jsonMapper.readValue(json, RESPONSE);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * @param jsonMapper a mapper
     * @param response   a response
     * @return the response as a map
     */
    public static Map<String, Object> toMap(JsonMapper jsonMapper, JsonNode response) {
        try {
            return jsonMapper.readValueFromTree(response, Argument.mapOf(String.class, Object.class));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
