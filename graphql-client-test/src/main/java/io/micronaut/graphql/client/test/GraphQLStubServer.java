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
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.type.Argument;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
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
 * answered with a GraphQL error that names the stubbed operations. A request that picks no
 * operation of its document, by a name that the document does not define, or without a name for a
 * document that has not exactly one operation, gets status {@code 422}. So does a request with
 * neither a document nor the hash of a persisted query.</p>
 *
 * <p>The stub serves every path and takes {@code POST} requests of {@code application/json} and
 * {@code GET} requests. Another method, {@code HEAD} included, gets status {@code 405}, and so
 * does an operation other than a query over {@code GET}, each with an {@code Allow} header. It
 * answers queries and mutations only: a subscription gets status {@code 422}, and a WebSocket
 * handshake {@code 501}. It answers a request that sends only the hash of a persisted query as the
 * server of Micronaut GraphQL does with automatic persisted queries, with
 * {@code PersistedQueryNotFound} and status {@code 422}, but each time, so that the client sends
 * the document; it checks neither the hash nor the version of the extension. It does not validate documents, variables or data against a
 * schema.</p>
 *
 * <p>The messages of its refusals are its own, not those of the server of Micronaut GraphQL. Unlike
 * that server, it ignores the {@code Accept} header and answers with
 * {@code application/graphql-response+json}, takes the last value of a {@code GET} parameter that
 * is given twice, and sets no limit on the size of a request.</p>
 *
 * @since 6.0.0
 */
@Experimental
public final class GraphQLStubServer implements AutoCloseable {

    private static final String GRAPHQL_RESPONSE = "application/graphql-response+json";
    private static final String PERSISTED_QUERY = "persistedQuery";
    private static final String VARIABLES = "variables";
    private static final String EXTENSIONS = "extensions";
    private static final Argument<Map<String, Object>> MAP = Argument.mapOf(String.class, Object.class);
    private static final Argument<Object> ANY = Argument.OBJECT_ARGUMENT;
    private static final Argument<JsonNode> TREE = Argument.of(JsonNode.class);

    private final JsonMapper jsonMapper = JsonMapper.createDefault();
    private final Map<String, Answer> answers = new ConcurrentHashMap<>();
    private final List<StubRequest> requests = new CopyOnWriteArrayList<>();
    private final HttpServer server;
    private final ExecutorService executor;
    private final URI uri;

    private GraphQLStubServer() {
        InetAddress loopback = InetAddress.getLoopbackAddress();
        try {
            server = HttpServer.create(new InetSocketAddress(loopback, 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException("The GraphQL stub server cannot listen on " + loopback, e);
        }
        try {
            uri = new URI("http", null, loopback.getHostAddress(), server.getAddress().getPort(), null, null, null);
        } catch (URISyntaxException e) {
            server.stop(0);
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
     * included. A request that the server refused before reading it, because of its method or content
     * type, or because it asks for a WebSocket, and one that is malformed, is not in the list.
     * @since 6.0.0
     */
    public List<StubRequest> requests() {
        return List.copyOf(requests);
    }

    /**
     * Clears all registered stubs and recorded requests.
     *
     * @since 6.0.0
     */
    public void reset() {
        answers.clear();
        requests.clear();
    }

    /**
     * Stops the server: its connections are closed and its threads end.
     */
    @Override
    public void close() {
        // the connections first, which ends a handler that still waits for its request
        server.stop(0);
        executor.close();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String method = exchange.getRequestMethod();
            // not every Upgrade: an HTTP client may offer HTTP/2 on any request
            if ("websocket".equalsIgnoreCase(exchange.getRequestHeaders().getFirst("Upgrade"))) {
                refuse(exchange, 501, "The GraphQL stub server has no WebSocket: it answers queries and mutations only");
                return;
            }
            Request request;
            try {
                if ("POST".equals(method)) {
                    if (!isJson(exchange.getRequestHeaders().getFirst("Content-Type"))) {
                        refuse(exchange, 415, "The GraphQL stub server takes POST requests of application/json only");
                        return;
                    }
                    request = read(exchange, jsonMapper.readValue(exchange.getRequestBody().readAllBytes(), MAP));
                } else if ("GET".equals(method)) {
                    request = read(exchange, parameters(exchange.getRequestURI().getRawQuery()));
                } else {
                    exchange.getResponseHeaders().set("Allow", "GET, POST");
                    refuse(exchange, 405, "The GraphQL stub server takes GET and POST requests, not " + method);
                    return;
                }
            } catch (WrongTypeException e) {
                refuse(exchange, 422, e.getMessage());
                return;
            } catch (IOException | IllegalArgumentException | InvalidSyntaxException e) {
                refuse(exchange, 400, "The GraphQL stub server cannot read the request: " + e.getMessage());
                return;
            }
            requests.add(request.recorded());
            answer(exchange, request);
        }
    }

    private static boolean isJson(@Nullable String contentType) {
        return contentType != null && "application/json".equalsIgnoreCase(contentType.split(";", 2)[0].strip());
    }

    private Request read(HttpExchange exchange, @Nullable Map<String, Object> body) throws IOException {
        if (body == null) {
            throw new IllegalArgumentException("it has no body");
        }
        // in the order of the server, which refuses a request for the first member that is wrong
        Map<String, @Nullable Object> extensions = object(EXTENSIONS, body.get(EXTENSIONS));
        String documentId = string("documentId", body.get("documentId"));
        Object document = body.get("query");
        if (document != null && documentId != null) {
            throw new IllegalArgumentException("it has both a query and a documentId");
        }
        // beside the hash of a persisted query, an empty document is none, as the server takes it
        if ("".equals(document) && extensions.get(PERSISTED_QUERY) != null) {
            document = null;
        }
        if (document != null && !(document instanceof String)) {
            throw new WrongTypeException("The query parameter must be a string");
        }
        String query = (String) document;
        String operationName = string("operationName", body.get("operationName"));
        Map<String, @Nullable Object> variables = object(VARIABLES, body.get(VARIABLES));
        OperationDefinition operation = query == null ? null : operation(Parser.parse(query), operationName);
        if (operationName == null && operation != null) {
            operationName = operation.getName();
        }
        Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        exchange.getRequestHeaders().forEach((name, values) -> headers.put(name, List.copyOf(values)));
        StubRequest recorded = new StubRequest(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
            Collections.unmodifiableMap(headers), query, documentId, operationName, variables, extensions);
        return new Request(recorded, operation, documentId);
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
     * An optional parameter that is a string, null if it is empty, as the server takes it.
     */
    private static @Nullable String string(String name, @Nullable Object value) {
        if ("".equals(value)) {
            return null;
        }
        if (value == null || value instanceof String) {
            return (String) value;
        }
        throw new WrongTypeException("The " + name + " parameter must be a string");
    }

    private static Map<String, @Nullable Object> object(String name, @Nullable Object value) {
        if (value == null) {
            return Map.of();
        }
        if (!(value instanceof Map<?, ?> map)) {
            throw new WrongTypeException("The " + name + " parameter must be a JSON object");
        }
        Map<String, @Nullable Object> object = new LinkedHashMap<>();
        map.forEach((key, member) -> object.put(String.valueOf(key), member));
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
            // a parameter without "=" has the empty value
            String name = URLDecoder.decode(equals < 0 ? pair : pair.substring(0, equals), StandardCharsets.UTF_8);
            String value = equals < 0 ? "" : URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8);
            // GraphQL over HTTP treats an empty optional parameter as omitted
            if (value.isEmpty() && !"query".equals(name)) {
                continue;
            }
            boolean json = VARIABLES.equals(name) || EXTENSIONS.equals(name);
            Object decoded = json ? jsonMapper.readValue(value, ANY) : value;
            // the text null is not an omitted parameter: the server cannot read it
            if (decoded == null) {
                throw new IllegalArgumentException("The " + name + " parameter is null");
            }
            parameters.put(name, decoded);
        }
        return parameters;
    }

    private void answer(HttpExchange exchange, Request request) throws IOException {
        StubRequest received = request.recorded();
        if (received.query() == null) {
            answerWithoutQuery(exchange, request);
            return;
        }
        String name = received.operationName();
        OperationDefinition operation = request.operation();
        // the server runs the operation that the name picks, or else the only one of the document
        if (operation == null) {
            refuse(exchange, 422, name == null
                ? "The request has no operationName, and its document has not exactly one operation"
                : "The document has no operation " + name);
            return;
        }
        // a GET must be safe, so it runs a query only
        if ("GET".equals(received.method()) && operation.getOperation() != OperationDefinition.Operation.QUERY) {
            exchange.getResponseHeaders().set("Allow", "POST");
            refuse(exchange, 405, "The GraphQL stub server runs only a query over GET: send this operation by POST");
            return;
        }
        if (operation.getOperation() == OperationDefinition.Operation.SUBSCRIPTION) {
            refuse(exchange, 422, "The GraphQL stub server answers queries and mutations only, not subscriptions");
            return;
        }
        Answer answer = name == null ? null : answers.get(name);
        if (answer == null) {
            refuse(exchange, 200, "No stub for "
                + (name == null ? "an anonymous operation" : "the operation " + name)
                + ". Stubbed operations: "
                + (answers.isEmpty() ? "none" : String.join(", ", new TreeSet<>(answers.keySet()))));
        } else {
            respond(exchange, answer.status(), answer.body());
        }
    }

    private void answerWithoutQuery(HttpExchange exchange, Request request) throws IOException {
        // a client that sends a documentId does not send the document after a refusal
        if (request.documentId() != null || request.recorded().extensions().get(PERSISTED_QUERY) == null) {
            refuse(exchange, 422, "The query parameter is required");
            return;
        }
        // the answer of the server with automatic persisted queries, which no cache keeps
        if ("GET".equals(request.recorded().method())) {
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
        }
        respond(exchange, 422,
            "{\"errors\":[{\"message\":\"PersistedQueryNotFound\",\"extensions\":{\"code\":\"PERSISTED_QUERY_NOT_FOUND\"}}]}");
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
        try {
            // in an array, as a parser may ignore what follows a value
            JsonNode array = jsonMapper.readValue("[" + json + ",0]", TREE);
            if (array.size() == 2 && (array.get(0).isObject() || array.get(0).isNull())) {
                // the text, not the parsed node, which would not keep every number
                return "{\"data\":" + json + "}";
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("The data of a GraphQL response is not JSON: " + json, e);
        }
        throw new IllegalArgumentException("The data of a GraphQL response must be a JSON object or null: " + json);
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
         * Answers with data.
         *
         * @param data the {@code data} of the response, as JSON: an object or {@code null}
         * @return the server
         * @throws IllegalArgumentException if the data is not a JSON object or {@code null}
         * @since 6.0.0
         */
        public GraphQLStubServer thenData(String data) {
            return put(new Answer(200, data(data)));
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
            return put(new Answer(200, errors(all)));
        }

        /**
         * Answers with a status and a body, sent as it is: for an HTTP failure, or a response that
         * the other methods cannot write, such as one with both data and errors. The content type is
         * {@code application/graphql-response+json} for a body that starts with <code>{</code>, and
         * {@code text/plain} for another one.
         *
         * @param status the HTTP status, from 200 to 599
         * @param body   the body, empty for status {@code 204}, {@code 205} or {@code 304}
         * @return the server
         * @throws IllegalArgumentException if the status is out of range, or a status that has no
         * body is given one
         * @since 6.0.0
         */
        public GraphQLStubServer thenStatus(int status, String body) {
            if (status < 200 || status > 599) {
                throw new IllegalArgumentException("The status of a stubbed response must be from 200 to 599, not " + status);
            }
            if ((status == 204 || status == 205 || status == 304) && !body.isEmpty()) {
                throw new IllegalArgumentException("A response with status " + status + " has no body: stub it with \"\"");
            }
            return put(new Answer(status, body));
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
        private final @Nullable String documentId;
        private final @Nullable String operationName;
        private final Map<String, @Nullable Object> variables;
        private final Map<String, @Nullable Object> extensions;

        private StubRequest(String method,
                            String path,
                            Map<String, List<String>> headers,
                            @Nullable String query,
                            @Nullable String documentId,
                            @Nullable String operationName,
                            Map<String, @Nullable Object> variables,
                            Map<String, @Nullable Object> extensions) {
            this.method = method;
            this.path = path;
            this.headers = headers;
            this.query = query;
            this.documentId = documentId;
            this.operationName = operationName;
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
         * @return the document, or null if the request has none, as one that sends only the
         * hash of a persisted query
         * @since 6.0.0
         */
        public @Nullable String query() {
            return query;
        }

        /**
         * @return the persisted document id, or null if the request has none
         * @since 6.0.0
         */
        public @Nullable String documentId() {
            return documentId;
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
         * @return the variables, empty if the request has none. A decimal number, such as a
         * {@code BigDecimal} of {@code 1.10}, is recorded as the {@code Double} {@code 1.1}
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
                + ", query=" + query + ", variables=" + variables
                + ", extensions=" + extensions + "]";
        }
    }

    private record Request(StubRequest recorded, @Nullable OperationDefinition operation, @Nullable String documentId) {
    }

    /**
     * A parameter of a type that the server answers with status {@code 422}.
     */
    private static final class WrongTypeException extends RuntimeException {

        private WrongTypeException(String message) {
            super(message);
        }
    }

    private record Answer(int status, String body) {
    }
}
