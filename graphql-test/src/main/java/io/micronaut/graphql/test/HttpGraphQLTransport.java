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
package io.micronaut.graphql.test;

import io.micronaut.core.type.Argument;
import io.micronaut.graphql.GraphQLMediaType;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.http.client.StreamingHttpClient;
import io.micronaut.json.JsonMapper;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import org.jspecify.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;

/**
 * Sends requests over HTTP, as the GraphQL over HTTP specification defines: a query or a mutation
 * with a JSON {@code POST}, and a subscription with a {@code POST} whose response is a stream of
 * server-sent events, which needs {@code graphql.http.sse.enabled}.
 *
 * <pre>{@code
 * GraphQLTester tester = GraphQLTester.create(new HttpGraphQLTransport(client, "/graphql", jsonMapper), jsonMapper);
 * }</pre>
 *
 * <p>A response with an error status, such as that of a document that does not validate, is
 * given as its body, with its errors.</p>
 *
 * @since 6.0.0
 */
public final class HttpGraphQLTransport implements GraphQLTransport {

    private static final Argument<Map<String, Object>> RESPONSE = Argument.mapOf(String.class, Object.class);

    private final HttpClient client;
    private final String path;
    private final JsonMapper jsonMapper;

    /**
     * @param client     the client, such as one injected with {@code @Client("/")}
     * @param path       the path of the GraphQL endpoint, such as {@code /graphql}
     * @param jsonMapper reads the events of subscriptions
     */
    public HttpGraphQLTransport(HttpClient client, String path, JsonMapper jsonMapper) {
        this.client = client;
        this.path = path;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public CompletionStage<Map<String, Object>> execute(GraphQLRequest request) {
        HttpRequest<?> httpRequest = HttpRequest.POST(path, body(request))
            .contentType(MediaType.APPLICATION_JSON_TYPE)
            .accept(GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON_TYPE, MediaType.APPLICATION_JSON_TYPE);
        return Mono.from(client.retrieve(httpRequest, RESPONSE, RESPONSE))
            .onErrorResume(HttpClientResponseException.class, e -> e.getResponse().getBody(RESPONSE)
                .map(Mono::just)
                .orElseGet(() -> Mono.error(e)))
            .toFuture();
    }

    @Override
    public Publisher<Map<String, Object>> executeSubscription(GraphQLRequest request) {
        if (!(client instanceof StreamingHttpClient streamingClient)) {
            return Flux.error(new UnsupportedOperationException("The HTTP client cannot stream a response: " + client));
        }
        HttpRequest<?> httpRequest = HttpRequest.POST(path, body(request))
            .contentType(MediaType.APPLICATION_JSON_TYPE)
            .accept(MediaType.TEXT_EVENT_STREAM_TYPE, GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON_TYPE);
        return Flux.defer(() -> {
            EventParser parser = new EventParser();
            return Flux.from(streamingClient.exchangeStream(httpRequest))
                .concatMapIterable(response -> {
                    if (!response.getContentType().map(MediaType.TEXT_EVENT_STREAM_TYPE::matches).orElse(false)) {
                        // a request error, answered with a JSON response instead of a stream
                        parser.json = true;
                    }
                    return parser.feed(response.body().toByteArray());
                })
                .concatWith(Flux.defer(() -> Flux.fromIterable(parser.finish())))
                .takeWhile(event -> !"complete".equals(event.name()))
                .filter(event -> "next".equals(event.name()))
                .map(event -> read(event.data()));
        }).onErrorResume(HttpClientResponseException.class, e -> {
            // the server answers with an error status only a request that it did not execute,
            // and the streaming client does not read the body of such a response: the request
            // is sent again for its JSON response, which has the errors
            return Mono.fromCompletionStage(() -> execute(request));
        });
    }

    private Map<String, Object> read(String json) {
        try {
            return jsonMapper.readValue(json, RESPONSE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Map<String, Object> body(GraphQLRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", request.getDocument());
        if (request.getOperationName() != null) {
            body.put("operationName", request.getOperationName());
        }
        if (!request.getVariables().isEmpty()) {
            body.put("variables", request.getVariables());
        }
        if (!request.getExtensions().isEmpty()) {
            body.put("extensions", request.getExtensions());
        }
        return body;
    }

    /**
     * An event of a stream.
     *
     * @param name the name of the event
     * @param data its data
     */
    private record ServerSentEvent(String name, String data) {
    }

    /**
     * Reads the events of a stream, from its chunks, as the
     * <a href="https://html.spec.whatwg.org/multipage/server-sent-events.html">specification</a>
     * defines, without the fields that GraphQL does not use.
     */
    private static final class EventParser {

        private final ByteArrayOutputStream pending = new ByteArrayOutputStream();
        private boolean json;

        List<ServerSentEvent> feed(byte[] chunk) {
            pending.writeBytes(chunk);
            if (json) {
                return List.of();
            }
            byte[] bytes = pending.toByteArray();
            int end = lastBlankLine(bytes);
            if (end < 0) {
                return List.of();
            }
            // decoded only up to the end of an event, so that a character split between two
            // chunks is decoded whole
            String text = new String(bytes, 0, end, StandardCharsets.UTF_8).replace("\r\n", "\n");
            pending.reset();
            pending.write(bytes, end, bytes.length - end);
            List<ServerSentEvent> events = new ArrayList<>();
            for (String block : text.split("\n\n")) {
                ServerSentEvent event = event(block);
                if (event != null) {
                    events.add(event);
                }
            }
            return events;
        }

        /**
         * @return the index after the last blank line, which ends an event, or -1
         */
        private static int lastBlankLine(byte[] bytes) {
            for (int i = bytes.length - 1; i > 0; i--) {
                if (bytes[i] == '\n' && (bytes[i - 1] == '\n' || i > 2 && bytes[i - 1] == '\r' && bytes[i - 2] == '\n')) {
                    return i + 1;
                }
            }
            return -1;
        }

        List<ServerSentEvent> finish() {
            String text = pending.toString(StandardCharsets.UTF_8);
            if (json) {
                // the response to a request that was not executed, as a single result
                return text.isBlank() ? List.of() : List.of(new ServerSentEvent("next", text));
            }
            ServerSentEvent event = text.isBlank() ? null : event(text);
            return event == null ? List.of() : List.of(event);
        }

        private static @Nullable ServerSentEvent event(String block) {
            String name = "message";
            StringBuilder data = null;
            for (String line : block.split("\n")) {
                if (line.startsWith(":")) {
                    // a comment, such as a keep-alive
                    continue;
                }
                int colon = line.indexOf(':');
                String field = colon < 0 ? line : line.substring(0, colon);
                String value = colon < 0 ? "" : line.substring(colon + 1);
                if (value.startsWith(" ")) {
                    value = value.substring(1);
                }
                if (field.equals("event")) {
                    name = value;
                } else if (field.equals("data")) {
                    data = data == null ? new StringBuilder(value) : data.append('\n').append(value);
                }
            }
            return data == null ? null : new ServerSentEvent(name, data.toString());
        }
    }
}
