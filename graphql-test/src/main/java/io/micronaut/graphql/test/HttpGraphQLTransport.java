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

import io.micronaut.core.io.buffer.ByteArrayBufferFactory;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.GraphQLMediaType;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.http.ByteBodyHttpResponse;
import io.micronaut.http.HttpHeaders;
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
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Sends requests over HTTP, as the GraphQL over HTTP specification defines: a query or a mutation
 * with a JSON {@code POST}, and a subscription with a {@code POST} whose response is a stream of
 * server-sent events, which needs {@code graphql.http.sse.enabled}.
 *
 * <pre>{@code
 * GraphQLTester tester = GraphQLTester.create(new HttpGraphQLTransport(client, "/graphql", jsonMapper), jsonMapper);
 * }</pre>
 *
 * <p>An incremental delivery response, which a server that supports {@code @defer} or
 * {@code @stream} may send as a {@code multipart/mixed} response or as results that say whether
 * more follow ({@code hasNext}), fails a request run with {@code execute()} or
 * {@code executeSubscription()}, which read results that are whole. {@code executeIncremental()}
 * reads the initial result and each incremental payload, sent as server-sent events.</p>
 *
 * <p>A response with an error status whose body is a GraphQL response, such as that of a document
 * that does not validate, is given as that response, with its errors. Any other response with an
 * error status, such as a {@code 404} of a path that is not the GraphQL endpoint, fails the
 * request, as does a successful response whose body is not a GraphQL response, such as that of a
 * health endpoint.</p>
 *
 * <p>A stream of events that ends before its {@code complete} event, for example because the
 * connection was lost, fails the subscription, unless the subscriber cancelled it first.</p>
 *
 * @since 6.0.0
 */
public final class HttpGraphQLTransport implements GraphQLTransport {

    private static final Argument<Map<String, Object>> RESPONSE = Argument.mapOf(String.class, Object.class);
    private static final Set<String> RESULT_ENTRIES = Set.of("data", "errors", "extensions");
    private static final ByteBodyFactory BODIES = ByteBodyFactory.createDefault(ByteArrayBufferFactory.INSTANCE);

    private final HttpClient client;
    private final String path;
    private final JsonMapper jsonMapper;

    /**
     * @param client     the client, such as one injected with {@code @Client("/")}
     * @param path       the path of the GraphQL endpoint, such as {@code /graphql}
     * @param jsonMapper writes the requests and reads the events of subscriptions
     */
    public HttpGraphQLTransport(HttpClient client, String path, JsonMapper jsonMapper) {
        this.client = client;
        this.path = path;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public CompletionStage<Map<String, Object>> execute(GraphQLRequest request) {
        return execute(request, Map.of());
    }

    @Override
    public CompletionStage<Map<String, Object>> execute(GraphQLRequest request, Map<String, String> headers) {
        MutableHttpRequest<?> httpRequest = HttpRequest.POST(path, body(request))
            .contentType(MediaType.APPLICATION_JSON_TYPE)
            .accept(GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON_TYPE, MediaType.APPLICATION_JSON_TYPE);
        headers.forEach(httpRequest::header);
        return Mono.from(client.exchange(httpRequest, RESPONSE, RESPONSE))
            .flatMap(response -> {
                if (isMultipart(response)) {
                    return Mono.error(incremental());
                }
                Map<String, Object> body = response.getBody(RESPONSE).orElse(null);
                if (body != null && isIncremental(body)) {
                    return Mono.error(incremental());
                }
                // a client that does not raise an error for an error status gives the response
                // here: its body is held to what the body of an error response must be. The
                // numeric code, as a status that HttpStatus does not name, such as 599, has none
                boolean graphQL = body != null
                    && (response.code() >= 400 ? isGraphQLResponse(body) : isResult(body));
                return graphQL ? Mono.just(body) : Mono.error(notGraphQL(response, null));
            })
            .onErrorResume(HttpClientResponseException.class, e -> {
                HttpResponse<?> response = e.getResponse();
                Map<String, Object> body = isMultipart(response) ? null : response.getBody(RESPONSE).orElse(null);
                if (isMultipart(response) || body != null && isIncremental(body)) {
                    return Mono.error(incremental());
                }
                return body != null && isGraphQLResponse(body) ? Mono.just(body) : Mono.error(notGraphQL(response, e));
            })
            .toFuture();
    }

    @Override
    public Publisher<Map<String, Object>> executeSubscription(GraphQLRequest request) {
        return executeSubscription(request, Map.of());
    }

    @Override
    public Publisher<Map<String, Object>> executeSubscription(GraphQLRequest request, Map<String, String> headers) {
        return stream(request, headers, false);
    }

    /**
     * Streams the results of a request as server-sent events.
     *
     * @param request     the request
     * @param headers     the request headers to send
     * @param incremental whether the results may be incremental: the initial result of an
     *                    operation that defers fragments, then each incremental payload
     * @return the results
     */
    private Publisher<Map<String, Object>> stream(GraphQLRequest request, Map<String, String> headers, boolean incremental) {
        if (!(client instanceof RawHttpClient rawClient)) {
            return Flux.error(new UnsupportedOperationException("The HTTP client cannot stream a response: " + client));
        }
        Map<String, String> headerCopy = Map.copyOf(headers);
        return Flux.defer(() -> {
            byte[] json;
            try {
                json = jsonMapper.writeValueAsBytes(body(request));
            } catch (IOException e) {
                return Flux.error(new UncheckedIOException(e));
            }
            MutableHttpRequest<?> httpRequest = HttpRequest.POST(path, null)
                .contentType(MediaType.APPLICATION_JSON_TYPE);
            if (incremental) {
                // a server streams a query or a mutation only to a client that prefers a stream: one
                // that accepts a JSON response as well is given that
                httpRequest.header(HttpHeaders.ACCEPT, MediaType.TEXT_EVENT_STREAM + ", "
                    + GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON + ";q=0.9");
            } else {
                httpRequest.accept(MediaType.TEXT_EVENT_STREAM_TYPE, GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON_TYPE);
            }
            headerCopy.forEach(httpRequest::header);
            // a raw exchange gives the response whatever its status, so that the body of an error
            // response is read from the one request that was sent
            return Flux.from(rawClient.exchange(httpRequest, BODIES.adapt(json), null))
                .concatMap(response -> results(response, incremental));
        });
    }

    @Override
    public Publisher<Map<String, Object>> executeIncremental(GraphQLRequest request) {
        return executeIncremental(request, Map.of());
    }

    @Override
    public Publisher<Map<String, Object>> executeIncremental(GraphQLRequest request, Map<String, String> headers) {
        // the initial result and the incremental payloads are streamed as server-sent events, as
        // the events of a subscription are
        return stream(request, headers, true);
    }

    private Publisher<Map<String, Object>> results(HttpResponse<?> response, boolean incremental) {
        if (!(response instanceof ByteBodyHttpResponse<?> bodyResponse)) {
            return Flux.error(new IllegalStateException("The response has no body to read: " + response));
        }
        ByteBody body = bodyResponse.byteBody();
        boolean stream = response.getContentType().map(MediaType.TEXT_EVENT_STREAM_TYPE::matches).orElse(false);
        if (stream && response.code() < 300) {
            ServerSentEventParser parser = new ServerSentEventParser();
            AtomicBoolean completed = new AtomicBoolean();
            return Flux.from(body.toByteArrayPublisher())
                .concatMapIterable(parser::feed)
                .takeWhile(event -> {
                    if (ServerSentEventParser.COMPLETE.equals(event.name())) {
                        completed.set(true);
                        return false;
                    }
                    return true;
                })
                .filter(event -> "next".equals(event.name()))
                .<Map<String, Object>>handle((event, sink) -> {
                    // each event is a GraphQL result, as the body of a successful response is
                    Map<String, Object> result = read(event.data());
                    if (incremental && isIncremental(result)) {
                        sink.next(result);
                    } else if (isIncremental(result)) {
                        sink.error(incremental());
                    } else if (isResult(result)) {
                        sink.next(result);
                    } else {
                        sink.error(notGraphQL(response, null));
                    }
                })
                // not reached by a subscriber that cancels once it has the results it wants
                .concatWith(Mono.defer(() -> completed.get() ? Mono.empty() : Mono.error(new IllegalStateException(
                    "The stream of events ended before its complete event: results may be missing"))))
                .doFinally(signal -> bodyResponse.close());
        }
        if (isMultipart(response)) {
            bodyResponse.close();
            return Flux.error(incremental());
        }
        // a request that the server did not execute, answered with a JSON response: its errors are
        // the only result, as long as it is a GraphQL response
        return Mono.fromCompletionStage(body::buffer)
            .map(buffered -> {
                try (CloseableAvailableByteBody bytes = buffered) {
                    return bytes.toByteArray();
                }
            })
            .<Map<String, Object>>handle((bytes, sink) -> {
                Map<String, Object> result = bytes.length == 0 ? null : readOrNull(bytes);
                if (incremental && result != null && isIncremental(result)) {
                    sink.next(result);
                } else if (result != null && isIncremental(result)) {
                    sink.error(incremental());
                } else if (result != null && isGraphQLResponse(result)) {
                    sink.next(result);
                } else {
                    sink.error(notGraphQL(response, null));
                }
            })
            .doFinally(signal -> bodyResponse.close());
    }

    /**
     * @return whether the response is a {@code multipart/mixed} response, as a server sends the
     * incremental results of a document with {@code @defer} or {@code @stream}
     */
    private static boolean isMultipart(HttpResponse<?> response) {
        return response.getContentType()
            .map(type -> "multipart".equalsIgnoreCase(type.getType()) && "mixed".equalsIgnoreCase(type.getSubtype()))
            .orElse(false);
    }

    /**
     * @return whether a result is one of the incremental results of a document with
     * {@code @defer} or {@code @stream}, which say whether more follow
     */
    private static boolean isIncremental(Map<String, Object> result) {
        return result.containsKey("hasNext");
    }

    private static IllegalStateException incremental() {
        return new IllegalStateException("The response is an incremental delivery response, of a document with @defer or @stream, "
            + "which execute() and executeSubscription() do not read: run it with executeIncremental(), or without them");
    }

    private static IllegalStateException notGraphQL(HttpResponse<?> response, @Nullable Throwable cause) {
        return new IllegalStateException("The response is not a GraphQL response: " + response.code()
            + " " + response.reason(), cause);
    }

    /**
     * The body of a successful response is taken for a GraphQL response only if it has data, an
     * object or null, or errors, as the GraphQL response of a request with errors has, and no
     * entries other than data, errors and extensions.
     *
     * @return whether the body of a successful response is a GraphQL response
     */
    private static boolean isResult(Map<String, Object> response) {
        if (!RESULT_ENTRIES.containsAll(response.keySet())) {
            return false;
        }
        if (response.containsKey("errors")) {
            return isGraphQLResponse(response);
        }
        return response.containsKey("data") && (response.get("data") == null || response.get("data") instanceof Map<?, ?>);
    }

    /**
     * The body of a response with an error status is taken for a GraphQL response only if it is
     * the response to a request with errors: a non-empty list of errors, each with a message, and
     * data, if any, that is an object or null.
     *
     * @return whether the body of an error response is a GraphQL response
     */
    private static boolean isGraphQLResponse(Map<String, Object> response) {
        if (!(response.get("errors") instanceof List<?> errors) || errors.isEmpty()) {
            return false;
        }
        for (Object error : errors) {
            if (!(error instanceof Map<?, ?> map) || !(map.get("message") instanceof String)) {
                return false;
            }
        }
        Object data = response.get("data");
        return data == null || data instanceof Map<?, ?>;
    }

    private Map<String, Object> read(String json) {
        try {
            return jsonMapper.readValue(json, RESPONSE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Map<String, Object> readOrNull(byte[] json) {
        try {
            return jsonMapper.readValue(json, RESPONSE);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static Map<String, Object> body(GraphQLRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        boolean persisted = request.getDocumentId() != null || request.getExtensions().get("persistedQuery") != null;
        // a request that names a persisted document is sent without a query, as the server refuses
        // one that has both a query, even an empty one, and an identifier
        if (!persisted || !request.getDocument().isEmpty()) {
            body.put("query", request.getDocument());
        }
        if (request.getDocumentId() != null) {
            body.put("documentId", request.getDocumentId());
        }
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
}
