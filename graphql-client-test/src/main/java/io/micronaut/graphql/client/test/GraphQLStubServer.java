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
package io.micronaut.graphql.client.test;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import graphql.language.Document;
import graphql.language.OperationDefinition;
import graphql.parser.InvalidSyntaxException;
import graphql.parser.Parser;
import io.micronaut.core.type.Argument;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A stub GraphQL over HTTP service for the tests of a client, which needs neither a real service
 * nor the GraphQL server of Micronaut. It listens on a free port of the loopback interface, and
 * answers each request with what was stubbed for the name of its operation:
 *
 * <pre>{@code
 * try (GraphQLStubServer stub = GraphQLStubServer.start()) {
 *     stub.on("BookById").thenData("{\"book\": null}");
 *     // run the client against stub.uri()
 * }
 * }</pre>
 *
 * <p>The name is the {@code operationName} of the request, or else the name of the only operation of
 * its document. An anonymous operation cannot be stubbed. A request that matches no stub is
 * answered with a GraphQL error that names the stubbed operations. A request that names a persisted
 * document by a {@code documentId} has no document to take a name from, so it is answered only if it
 * gives an {@code operationName}.</p>
 *
 * <p>The stub serves every path, takes {@code POST} and {@code GET} requests, and runs
 * subscriptions over server-sent events. It has no WebSocket. It answers a request that sends only
 * the hash of a persisted query with {@code PersistedQueryNotFound}, so that the client sends the
 * document. It does not validate documents, variables or data against a schema.</p>
 *
 * @since 6.0.0
 */
public final class GraphQLStubServer implements AutoCloseable {

    private static final String GRAPHQL_RESPONSE = "application/graphql-response+json";
    private static final String EVENT_STREAM = "text/event-stream";
    private static final Argument<Map<String, Object>> MAP = Argument.mapOf(String.class, Object.class);
    private static final Argument<JsonNode> TREE = Argument.of(JsonNode.class);

    private final JsonMapper jsonMapper = JsonMapper.createDefault();
    private final Map<String, Answer> answers = new ConcurrentHashMap<>();
    private final List<StubRequest> requests = new CopyOnWriteArrayList<>();
    private final CountDownLatch closed = new CountDownLatch(1);
    private final HttpServer server;
    private final ExecutorService executor;
    private final URI uri;

    private GraphQLStubServer() {
        InetAddress loopback = InetAddress.getLoopbackAddress();
        try {
            server = HttpServer.create(new InetSocketAddress(loopback, 0), 0);
            uri = new URI("http", null, loopback.getHostAddress(), server.getAddress().getPort(), null, null, null);
        } catch (IOException e) {
            throw new UncheckedIOException("The GraphQL stub server cannot listen on " + loopback, e);
        } catch (URISyntaxException e) {
            throw new IllegalStateException("The GraphQL stub server has no URI on " + loopback, e);
        }
        executor = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("graphql-stub-server-", 0).factory());
        server.setExecutor(executor);
        server.createContext("/", this::handle);
    }

    /**
     * Starts a stub server with no stubs.
     *
     * @return the server, which the caller closes
     * @since 6.0.0
     */
    public static GraphQLStubServer start() {
        GraphQLStubServer stub = new GraphQLStubServer();
        stub.server.start();
        return stub;
    }

    /**
     * @return the URL of the server, without a path, such as the value of
     * {@code micronaut.http.services.<id>.url}
     * @since 6.0.0
     */
    public URI uri() {
        return uri;
    }

    /**
     * Stubs an operation. The last stub of a name replaces those before it.
     *
     * @param operationName the name of the operation
     * @return what to answer it with
     * @since 6.0.0
     */
    public Stubbing on(String operationName) {
        return new Stubbing(operationName);
    }

    /**
     * @return the requests that the server has received so far, oldest first, the unmatched ones
     * included. A request that the server refused before matching it, because it cannot read it,
     * because of its method or because it asks for a WebSocket, is not in the list.
     * @since 6.0.0
     */
    public List<StubRequest> requests() {
        return List.copyOf(requests);
    }

    /**
     * Stops the server: its connections are closed, open event streams included, and its threads
     * end.
     */
    @Override
    public void close() {
        // the connections first, so that no open stream ends as a whole response does
        server.stop(0);
        closed.countDown();
        executor.close();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String method = exchange.getRequestMethod();
            // not every Upgrade: an HTTP client may offer HTTP/2 on any request
            if ("websocket".equalsIgnoreCase(exchange.getRequestHeaders().getFirst("Upgrade"))) {
                refuse(exchange, 501, "The GraphQL stub server has no WebSocket: subscribe over server-sent events");
                return;
            }
            Request request;
            try {
                if ("POST".equals(method)) {
                    request = read(exchange, jsonMapper.readValue(exchange.getRequestBody().readAllBytes(), MAP));
                } else if ("GET".equals(method)) {
                    request = read(exchange, parameters(exchange.getRequestURI().getRawQuery()));
                } else {
                    refuse(exchange, 405, "The GraphQL stub server takes GET and POST requests, not " + method);
                    return;
                }
            } catch (IOException | IllegalArgumentException | InvalidSyntaxException e) {
                refuse(exchange, 400, "The GraphQL stub server cannot read the request: " + e.getMessage());
                return;
            }
            requests.add(request.recorded());
            answer(exchange, request);
        }
    }

    private Request read(HttpExchange exchange, @Nullable Map<String, Object> body) throws IOException {
        if (body == null) {
            throw new IllegalArgumentException("it has no body");
        }
        String query = body.get("query") instanceof String text ? text : null;
        String operationName = body.get("operationName") instanceof String name ? name : null;
        OperationDefinition operation = query == null ? null : operation(Parser.parse(query), operationName);
        if (operationName == null && operation != null) {
            operationName = operation.getName();
        }
        Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        exchange.getRequestHeaders().forEach((name, values) -> headers.put(name, List.copyOf(values)));
        StubRequest recorded = new StubRequest(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
            Collections.unmodifiableMap(headers), query, operationName, documentId(body.get("documentId")),
            object(body.get("variables")), object(body.get("extensions")));
        return new Request(recorded,
            operation != null && operation.getOperation() == OperationDefinition.Operation.SUBSCRIPTION);
    }

    private static @Nullable OperationDefinition operation(Document document, @Nullable String operationName) {
        List<OperationDefinition> operations = document.getDefinitionsOfType(OperationDefinition.class);
        if (operationName == null) {
            return operations.size() == 1 ? operations.get(0) : null;
        }
        return operations.stream()
            .filter(operation -> operationName.equals(operation.getName()))
            .findFirst()
            .orElse(null);
    }

    /**
     * As the server of Micronaut GraphQL reads it: a string, of which an empty one is none.
     */
    private static @Nullable String documentId(@Nullable Object value) {
        if (value != null && !(value instanceof String)) {
            throw new IllegalArgumentException("its documentId must be a string");
        }
        String documentId = (String) value;
        return documentId == null || documentId.isEmpty() ? null : documentId;
    }

    private static Map<String, @Nullable Object> object(@Nullable Object value) {
        if (value == null) {
            return Map.of();
        }
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("its variables and extensions must be objects");
        }
        Map<String, @Nullable Object> object = new LinkedHashMap<>();
        map.forEach((name, member) -> object.put(String.valueOf(name), member));
        return Collections.unmodifiableMap(object);
    }

    /**
     * The parameters of a {@code GET} request, as the body of a {@code POST} request holds them.
     */
    private Map<String, Object> parameters(@Nullable String rawQuery) throws IOException {
        Map<String, Object> parameters = new LinkedHashMap<>();
        if (rawQuery == null) {
            return parameters;
        }
        for (String pair : rawQuery.split("&")) {
            int equals = pair.indexOf('=');
            if (equals < 0) {
                continue;
            }
            String name = URLDecoder.decode(pair.substring(0, equals), StandardCharsets.UTF_8);
            String value = URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8);
            boolean json = "variables".equals(name) || "extensions".equals(name);
            parameters.put(name, json ? jsonMapper.readValue(value, MAP) : value);
        }
        return parameters;
    }

    private void answer(HttpExchange exchange, Request request) throws IOException {
        StubRequest received = request.recorded();
        String documentId = received.documentId();
        if (received.query() == null && documentId == null && received.extensions().containsKey("persistedQuery")) {
            respond(exchange, 200,
                "{\"errors\":[{\"message\":\"PersistedQueryNotFound\",\"extensions\":{\"code\":\"PERSISTED_QUERY_NOT_FOUND\"}}]}");
            return;
        }
        String name = received.operationName();
        switch (name == null ? null : answers.get(name)) {
            case null -> refuse(exchange, 200, "No stub for "
                + unmatched(name, documentId)
                + ". Stubbed operations: "
                + (answers.isEmpty() ? "none" : String.join(", ", new TreeSet<>(answers.keySet()))));
            // a subscription takes a response that is not an event stream only for its errors
            case Answer.Data data when request.subscription() -> stream(exchange, List.of(data.body()), true);
            case Answer.Data data -> respond(exchange, 200, data.body());
            case Answer.Response response -> respond(exchange, response.status(), response.body());
            // without a document, only the stub tells that the operation is a subscription
            case Answer.Events events when request.subscription() || documentId != null && received.query() == null ->
                stream(exchange, events.bodies(), events.complete());
            case Answer.Events events -> refuse(exchange, 200,
                "The operation " + name + " is stubbed with events, but it is not a subscription");
        }
    }

    private static String unmatched(@Nullable String operationName, @Nullable String documentId) {
        if (operationName != null) {
            return "the operation " + operationName;
        }
        return documentId == null
            ? "an anonymous operation"
            : "a request with the documentId " + documentId + " and no operationName";
    }

    private void stream(HttpExchange exchange, List<String> bodies, boolean complete) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", EVENT_STREAM);
        exchange.sendResponseHeaders(200, 0);
        OutputStream out = exchange.getResponseBody();
        // the headers are sent with the first bytes, which a stream with no event yet would not write
        out.flush();
        for (String body : bodies) {
            StringBuilder event = new StringBuilder("event: next\n");
            body.lines().forEach(line -> event.append("data: ").append(line).append('\n'));
            out.write(event.append('\n').toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
        if (complete) {
            out.write("event: complete\ndata:\n\n".getBytes(StandardCharsets.UTF_8));
        } else {
            try {
                closed.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void refuse(HttpExchange exchange, int status, String message) throws IOException {
        respond(exchange, status, errors(List.of(message)));
    }

    private String errors(List<String> messages) {
        List<Map<String, String>> errors = new ArrayList<>(messages.size());
        for (String message : messages) {
            errors.add(Map.of("message", message));
        }
        try {
            return jsonMapper.writeValueAsString(Map.of("errors", errors));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", body.stripLeading().startsWith("{") ? GRAPHQL_RESPONSE : "text/plain; charset=utf-8");
        // a length of 0 would mean a chunked body of any length
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    /**
     * The body of a response with data, which must be an object or null.
     */
    private String data(String json) {
        String body = "{\"data\":" + json + "}";
        try {
            JsonNode data = jsonMapper.readValue(body, TREE).get("data");
            if (data != null && (data.isObject() || data.isNull())) {
                return body;
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("The data of a GraphQL response is not JSON: " + json, e);
        }
        throw new IllegalArgumentException("The data of a GraphQL response must be a JSON object or null: " + json);
    }

    /**
     * A response body given whole, which must be a JSON object.
     */
    private String response(String json) {
        try {
            JsonNode response = jsonMapper.readValue(json, TREE);
            if (response != null && response.isObject()) {
                return json;
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("A GraphQL response is not JSON: " + json, e);
        }
        throw new IllegalArgumentException("A GraphQL response must be a JSON object: " + json);
    }

    /**
     * What the server answers an operation with. Each method stubs the operation and gives the
     * server back.
     *
     * @since 6.0.0
     */
    public final class Stubbing {

        private final String operationName;

        private Stubbing(String operationName) {
            this.operationName = operationName;
        }

        /**
         * Answers with data. A subscription gets it as its one event, and completes.
         *
         * @param data the {@code data} of the response, as JSON: an object or {@code null}
         * @return the server
         * @throws IllegalArgumentException if the data is not a JSON object or {@code null}
         * @since 6.0.0
         */
        public GraphQLStubServer thenData(String data) {
            return put(new Answer.Data(data(data)));
        }

        /**
         * Answers with errors and no data, with status {@code 200}. The server of Micronaut GraphQL
         * answers some errors, such as those of a document that does not validate, with a 4xx
         * status: {@link #thenStatus(int, String)} stubs another status.
         *
         * @param message  the message of the first error
         * @param messages the messages of the other errors
         * @return the server
         * @since 6.0.0
         */
        public GraphQLStubServer thenErrors(String message, String... messages) {
            List<String> all = new ArrayList<>();
            all.add(message);
            Collections.addAll(all, messages);
            return put(new Answer.Response(200, errors(all)));
        }

        /**
         * Answers with a status and a body, sent as it is: for an HTTP failure, or a response that
         * the other methods cannot write, such as one with both data and errors.
         *
         * @param status the HTTP status, from 200 to 599
         * @param body   the body, empty for status {@code 204} or {@code 304}
         * @return the server
         * @throws IllegalArgumentException if the status is out of range, or a status that has no
         * body is given one
         * @since 6.0.0
         */
        public GraphQLStubServer thenStatus(int status, String body) {
            if (status < 200 || status > 599) {
                throw new IllegalArgumentException("The status of a stubbed response must be from 200 to 599, not " + status);
            }
            if ((status == 204 || status == 304) && !body.isEmpty()) {
                throw new IllegalArgumentException("A response with status " + status + " has no body: stub it with \"\"");
            }
            return put(new Answer.Response(status, body));
        }

        /**
         * Answers a subscription with an event of each data, and completes it.
         *
         * @param data the {@code data} of each event, as JSON
         * @return the server
         * @throws IllegalArgumentException if a data is not a JSON object or {@code null}
         * @since 6.0.0
         */
        public GraphQLStubServer thenEvents(String... data) {
            return events(true, data);
        }

        /**
         * Answers a subscription with an event of each response, sent as it is, and completes it: for
         * events that the other methods cannot write, such as one with {@code errors}.
         *
         * @param responses the whole body of each event, as a JSON object
         * @return the server
         * @throws IllegalArgumentException if a response is not a JSON object
         * @since 6.0.0
         */
        public GraphQLStubServer thenEventResponses(String... responses) {
            List<String> bodies = new ArrayList<>(responses.length);
            for (String json : responses) {
                bodies.add(response(json));
            }
            return put(new Answer.Events(List.copyOf(bodies), true));
        }

        /**
         * Answers a subscription with an event of each data, and leaves its stream open, until the
         * server is closed, which the client sees as a stream that was cut off.
         *
         * @param data the {@code data} of each event, as JSON
         * @return the server
         * @throws IllegalArgumentException if a data is not a JSON object or {@code null}
         * @since 6.0.0
         */
        public GraphQLStubServer thenOpenStream(String... data) {
            return events(false, data);
        }

        private GraphQLStubServer events(boolean complete, String[] data) {
            List<String> bodies = new ArrayList<>(data.length);
            for (String json : data) {
                bodies.add(data(json));
            }
            return put(new Answer.Events(List.copyOf(bodies), complete));
        }

        private GraphQLStubServer put(Answer answer) {
            answers.put(operationName, answer);
            return GraphQLStubServer.this;
        }
    }

    /**
     * A request that the server received.
     *
     * @since 6.0.0
     */
    public static final class StubRequest {

        private final String method;
        private final String path;
        private final Map<String, List<String>> headers;
        private final @Nullable String query;
        private final @Nullable String operationName;
        private final @Nullable String documentId;
        private final Map<String, @Nullable Object> variables;
        private final Map<String, @Nullable Object> extensions;

        private StubRequest(String method,
                            String path,
                            Map<String, List<String>> headers,
                            @Nullable String query,
                            @Nullable String operationName,
                            @Nullable String documentId,
                            Map<String, @Nullable Object> variables,
                            Map<String, @Nullable Object> extensions) {
            this.method = method;
            this.path = path;
            this.headers = headers;
            this.query = query;
            this.operationName = operationName;
            this.documentId = documentId;
            this.variables = variables;
            this.extensions = extensions;
        }

        /**
         * @return {@code POST} or {@code GET}
         * @since 6.0.0
         */
        public String method() {
            return method;
        }

        /**
         * @return the path, such as {@code /graphql}
         * @since 6.0.0
         */
        public String path() {
            return path;
        }

        /**
         * @return the headers, whose names are looked up in any case
         * @since 6.0.0
         */
        public Map<String, List<String>> headers() {
            return headers;
        }

        /**
         * @return the document, or null if the request has none, as one that names a
         * persisted document
         * @since 6.0.0
         */
        public @Nullable String query() {
            return query;
        }

        /**
         * @return the name of the operation, as the request says it, or else as its
         * document does, or null
         * @since 6.0.0
         */
        public @Nullable String operationName() {
            return operationName;
        }

        /**
         * @return the identifier of a persisted document, or null
         * @since 6.0.0
         */
        public @Nullable String documentId() {
            return documentId;
        }

        /**
         * @return the variables, empty if the request has none
         * @since 6.0.0
         */
        public Map<String, @Nullable Object> variables() {
            return variables;
        }

        /**
         * @return the extensions, empty if the request has none
         * @since 6.0.0
         */
        public Map<String, @Nullable Object> extensions() {
            return extensions;
        }

        /**
         * @return the request without its headers, which may hold credentials
         */
        @Override
        public String toString() {
            return "StubRequest[method=" + method + ", path=" + path + ", operationName=" + operationName
                + ", documentId=" + documentId + ", query=" + query + ", variables=" + variables
                + ", extensions=" + extensions + "]";
        }
    }

    private record Request(StubRequest recorded, boolean subscription) {
    }

    private sealed interface Answer {

        record Data(String body) implements Answer {
        }

        record Response(int status, String body) implements Answer {
        }

        record Events(List<String> bodies, boolean complete) implements Answer {
        }
    }
}
