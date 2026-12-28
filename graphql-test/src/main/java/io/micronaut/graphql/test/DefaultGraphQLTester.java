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

import graphql.language.Document;
import graphql.language.OperationDefinition;
import graphql.parser.Parser;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.graphql.StreamErrors;
import io.micronaut.json.JsonMapper;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.BaseSubscriber;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * The tester.
 *
 * @since 6.0.0
 */
@Internal
final class DefaultGraphQLTester implements GraphQLTester {

    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);
    private static final String VALUE = "value";

    /**
     * The operation types of a request that has a single response.
     */
    private static final Set<OperationDefinition.Operation> SINGLE_RESPONSE =
        Collections.unmodifiableSet(EnumSet.of(OperationDefinition.Operation.QUERY, OperationDefinition.Operation.MUTATION));

    private static final Object MISSING = new Object();
    private static final Object CANCELLED = new Object();

    private final GraphQLTransport transport;
    private final JsonMapper jsonMapper;
    private final Duration timeout;
    private final @Nullable Principal user;
    private final Map<String, String> defaultHeaders;

    DefaultGraphQLTester(GraphQLTransport transport, JsonMapper jsonMapper, Duration timeout, @Nullable Principal user) {
        this(transport, jsonMapper, timeout, user, Map.of());
    }

    DefaultGraphQLTester(GraphQLTransport transport, JsonMapper jsonMapper, Duration timeout,
                         @Nullable Principal user, Map<String, String> defaultHeaders) {
        this.transport = transport;
        this.jsonMapper = jsonMapper;
        this.timeout = timeout;
        this.user = user;
        this.defaultHeaders = defaultHeaders;
    }

    /**
     * @return headers by their names, which are the same in lower and upper case: a header replaces
     * the one that another case names
     */
    private static Map<String, String> headersByName() {
        return new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    }

    @Override
    public Request document(String document) {
        return new DefaultRequest(document, null);
    }

    @Override
    public Request documentId(String documentId) {
        return new DefaultRequest("", Objects.requireNonNull(documentId, "documentId"));
    }

    @Override
    public Request documentName(String name) {
        ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
        if (classLoader == null) {
            classLoader = DefaultGraphQLTester.class.getClassLoader();
        }
        for (String extension : List.of(".graphql", ".gql")) {
            try (InputStream in = classLoader.getResourceAsStream(DOCUMENTS_FOLDER + name + extension)) {
                if (in != null) {
                    return document(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        throw new IllegalArgumentException("No document " + DOCUMENTS_FOLDER + name + ".graphql or .gql on the classpath");
    }

    @Override
    public GraphQLTester withTimeout(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must be positive: " + timeout);
        }
        return new DefaultGraphQLTester(transport, jsonMapper, timeout, user, defaultHeaders);
    }

    @Override
    public GraphQLTester withHeader(String name, String value) {
        return withHeaders(Map.of(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, VALUE)));
    }

    @Override
    public GraphQLTester withHeaders(Map<String, String> headers) {
        Map<String, String> updated = headersByName();
        updated.putAll(defaultHeaders);
        Objects.requireNonNull(headers, "headers").forEach((k, v) ->
                updated.put(Objects.requireNonNull(k, "name"), Objects.requireNonNull(v, VALUE)));
        return new DefaultGraphQLTester(transport, jsonMapper, timeout, user, Collections.unmodifiableMap(updated));
    }

    @Override
    public GraphQLTester withUser(Principal user) {
        return new DefaultGraphQLTester(transport, jsonMapper, timeout, Objects.requireNonNull(user, "user"), defaultHeaders);
    }

    @Override
    public GraphQLTester withUser(String name, String... roles) {
        Objects.requireNonNull(name, "name");
        List<String> roleList = List.of(roles);
        Principal authentication;
        try {
            authentication = Authentications.of(name, roleList);
        } catch (NoClassDefFoundError e) {
            throw new IllegalStateException("withUser(name, roles) gives the user an Authentication of Micronaut Security, "
                + "which is not on the classpath: pass a Principal to withUser(Principal) instead", e);
        }
        return withUser(authentication);
    }

    private static AssertionError fail(String message) {
        return new AssertionError(message);
    }

    /**
     * Waits for a result until the timeout, and stops what still runs if there is none.
     */
    private <T> T await(CompletableFuture<T> result, Runnable stop) throws ExecutionException {
        try {
            // a timeout over the range of nanoseconds is the longest there is
            return result.get(TimeUnit.NANOSECONDS.convert(timeout), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            stop.run();
            throw fail("No response within " + timeout);
        } catch (InterruptedException e) {
            // the test runner stopped the test: what the request still runs is stopped too
            Thread.currentThread().interrupt();
            stop.run();
            throw fail("Interrupted while waiting for a response");
        }
    }

    private final class DefaultRequest implements Request {

        private final String document;
        private final @Nullable String documentId;
        private @Nullable String operationName;
        private final Map<String, Object> variables = new LinkedHashMap<>();
        private final Map<String, Object> extensions = new LinkedHashMap<>();
        private final Map<String, String> headers = headersByName();

        DefaultRequest(String document, @Nullable String documentId) {
            this.document = document;
            this.documentId = documentId;
        }

        @Override
        public Request operationName(@Nullable String operationName) {
            this.operationName = operationName;
            return this;
        }

        @Override
        public Request variable(String name, @Nullable Object value) {
            variables.put(name, value);
            return this;
        }

        @Override
        public Request variables(Map<String, ?> variables) {
            this.variables.putAll(variables);
            return this;
        }

        @Override
        public Request extension(String name, @Nullable Object value) {
            extensions.put(name, value);
            return this;
        }

        @Override
        public Request header(String name, String value) {
            headers.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, VALUE));
            return this;
        }

        @Override
        public Request headers(Map<String, String> headers) {
            Objects.requireNonNull(headers, "headers").forEach(this::header);
            return this;
        }

        @Override
        public Response execute() {
            if (operation() == OperationDefinition.Operation.SUBSCRIPTION) {
                // its response would be a stream of responses, which execute() cannot give
                throw new IllegalStateException("The operation is a subscription: run it with executeSubscription(), which gives its responses");
            }
            // a query or a mutation only, whatever the operation turns out to be, such as one that a
            // request names by its hash alone, which the executor resolves
            GraphQLRequest request = request().mutate().allowedOperations(SINGLE_RESPONSE).build();
            Map<String, String> headersSnapshot = headersSnapshot();
            CompletableFuture<Map<String, Object>> response = new CompletableFuture<>();
            // the transport's stage, or CANCELLED once the request has timed out, so that a stage
            // the transport returns after the timeout is cancelled too
            AtomicReference<Object> dispatched = new AtomicReference<>();
            // dispatched on a thread of its own, since an in-process execution runs synchronous
            // data fetchers on the thread that dispatches it: the timeout applies to them too. The
            // thread runs in the caller's propagated context, as the fetchers would otherwise
            Thread dispatch = Thread.ofVirtual().name("graphql-tester").unstarted(PropagatedContext.wrapCurrent(
                () -> dispatch(request, headersSnapshot, response, dispatched)));
            dispatch.start();
            try {
                return new DefaultResponse(await(response, () -> stop(dispatch, dispatched)));
            } catch (ExecutionException e) {
                throw new IllegalStateException("The request failed: " + e.getCause().getMessage(), e.getCause());
            }
        }

        private void dispatch(GraphQLRequest request, Map<String, String> headers,
                              CompletableFuture<Map<String, Object>> response, AtomicReference<Object> dispatched) {
            try {
                CompletionStage<Map<String, Object>> stage = send(request, headers);
                if (!dispatched.compareAndSet(null, stage)) {
                    cancel(stage);
                    return;
                }
                stage.whenComplete((result, error) -> {
                    if (error != null) {
                        response.completeExceptionally(StreamErrors.unwrap(error));
                    } else {
                        response.complete(result);
                    }
                });
            } catch (Throwable e) {
                response.completeExceptionally(e);
            }
        }

        private CompletionStage<Map<String, Object>> send(GraphQLRequest request, Map<String, String> headers) {
            if (user != null) {
                return transport.execute(request, headers, user);
            }
            return headers.isEmpty() ? transport.execute(request) : transport.execute(request, headers);
        }

        /**
         * Stops what a request still runs: a fetcher on the dispatching thread, if it can be
         * interrupted, and the execution, if its transport can cancel it.
         */
        private static void stop(Thread dispatch, AtomicReference<Object> dispatched) {
            dispatch.interrupt();
            if (dispatched.getAndSet(CANCELLED) instanceof CompletionStage<?> stage) {
                cancel(stage);
            }
        }

        private static void cancel(CompletionStage<?> stage) {
            try {
                if (stage instanceof Future<?> future) {
                    future.cancel(true);
                } else {
                    stage.toCompletableFuture().cancel(true);
                }
            } catch (UnsupportedOperationException ignored) {
                // a stage that cannot be cancelled, such as a minimal stage, or that does not
                // support toCompletableFuture(): the request is not answered in time all the same
            }
        }

        @Override
        public void executeAndVerify() {
            execute().errors().verify();
        }

        @Override
        public Subscription executeSubscription() {
            GraphQLRequest request = request();
            Map<String, String> headersSnapshot = headersSnapshot();
            if (user != null) {
                return new DefaultSubscription(transport.executeSubscription(request, headersSnapshot, user));
            }
            return new DefaultSubscription(headersSnapshot.isEmpty()
                ? transport.executeSubscription(request)
                : transport.executeSubscription(request, headersSnapshot));
        }

        @Override
        public Subscription executeIncremental() {
            GraphQLRequest request = request().mutate().incrementalDelivery(true).build();
            Map<String, String> headersSnapshot = headersSnapshot();
            if (user != null) {
                return new DefaultSubscription(transport.executeIncremental(request, headersSnapshot, user));
            }
            return new DefaultSubscription(headersSnapshot.isEmpty()
                ? transport.executeIncremental(request)
                : transport.executeIncremental(request, headersSnapshot));
        }

        private Map<String, String> headersSnapshot() {
            if (headers.isEmpty()) {
                return defaultHeaders;
            }
            Map<String, String> merged = headersByName();
            merged.putAll(defaultHeaders);
            merged.putAll(headers);
            return Collections.unmodifiableMap(merged);
        }

        /**
         * @return the type of the operation the request runs, or {@code null} if it is not known,
         * because the document does not parse or the operation is not in it, which the server
         * reports
         */
        private OperationDefinition.@Nullable Operation operation() {
            Document parsed;
            try {
                parsed = Parser.parse(document);
            } catch (RuntimeException e) {
                return null;
            }
            List<OperationDefinition> operations = parsed.getDefinitionsOfType(OperationDefinition.class);
            if (operationName == null) {
                return operations.size() == 1 ? operations.get(0).getOperation() : null;
            }
            for (OperationDefinition operation : operations) {
                if (operationName.equals(operation.getName())) {
                    return operation.getOperation();
                }
            }
            return null;
        }

        private GraphQLRequest request() {
            // copies, so that changing this request afterwards does not change one already built
            return GraphQLRequest.builder(document)
                .documentId(documentId)
                .operationName(operationName)
                .variables(Collections.unmodifiableMap(new LinkedHashMap<>(variables)))
                .extensions(Collections.unmodifiableMap(new LinkedHashMap<>(extensions)))
                .build();
        }
    }

    private final class DefaultSubscription implements Subscription {

        private final Publisher<Map<String, Object>> responses;

        DefaultSubscription(Publisher<Map<String, Object>> responses) {
            this.responses = responses;
        }

        @Override
        public Publisher<Response> toPublisher() {
            return Flux.from(responses).map(DefaultResponse::new);
        }

        @Override
        public List<Response> take(int count) {
            if (count < 0) {
                throw new IllegalArgumentException("count must be >= 0");
            }
            if (count == 0) {
                return List.of();
            }
            CompletableFuture<List<Response>> result = new CompletableFuture<>();
            // can be cancelled before the publisher returns from subscribe(), or even
            // before it calls onSubscribe, which a publisher may do and then wait
            BaseSubscriber<List<Response>> subscriber = new BaseSubscriber<>() {
                @Override
                protected void hookOnNext(List<Response> value) {
                    result.complete(value);
                }

                @Override
                protected void hookOnError(Throwable throwable) {
                    result.completeExceptionally(throwable);
                }

                @Override
                protected void hookOnComplete() {
                    result.complete(List.of());
                }
            };
            Thread runner = Thread.ofVirtual().name("graphql-tester-subscription").unstarted(PropagatedContext.wrapCurrent(() -> {
                try {
                    Flux.from(toPublisher())
                        .take(count)
                        .collectList()
                        .subscribe(subscriber);
                } catch (Throwable e) {
                    result.completeExceptionally(e);
                }
            }));
            runner.start();
            try {
                return await(result, () -> {
                    subscriber.dispose();
                    runner.interrupt();
                });
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof RuntimeException runtime) {
                    throw runtime;
                }
                if (cause instanceof Error error) {
                    throw error;
                }
                throw new IllegalStateException("The subscription failed: " + cause.getMessage(), cause);
            }
        }
    }

    private final class DefaultResponse implements Response, Errors {

        private final Map<String, Object> response;
        private final List<ResponseError> errors;
        private final List<ResponseError> unchecked;

        DefaultResponse(Map<String, Object> response) {
            this.response = response;
            this.errors = errors(response.get("errors"));
            this.unchecked = new ArrayList<>(errors);
        }

        @Override
        public Path path(String path) {
            verify();
            Object data = response.containsKey("data") ? response.get("data") : MISSING;
            return new DefaultPath("", data).path(path);
        }

        @Override
        public Errors errors() {
            return this;
        }

        @Override
        public Map<String, @Nullable Object> toMap() {
            return Collections.unmodifiableMap(response);
        }

        @Override
        public Errors filter(Predicate<ResponseError> predicate) {
            unchecked.removeIf(predicate);
            return this;
        }

        @Override
        public Errors expect(Predicate<ResponseError> predicate) {
            if (errors.stream().noneMatch(predicate)) {
                throw fail("No error matches; the errors are " + describe(errors));
            }
            return filter(predicate);
        }

        @Override
        public Errors verify() {
            if (!unchecked.isEmpty()) {
                throw fail("The response has errors that are neither filtered nor expected: " + describe(unchecked));
            }
            return this;
        }

        @Override
        public Errors satisfy(Consumer<List<ResponseError>> assertion) {
            assertion.accept(List.copyOf(errors));
            unchecked.clear();
            return this;
        }

        private String describe(List<ResponseError> errors) {
            if (errors.isEmpty()) {
                return "none";
            }
            StringBuilder builder = new StringBuilder();
            for (ResponseError error : errors) {
                builder.append("\n  - ").append(error.message());
                if (!error.pathString().isEmpty()) {
                    builder.append(" at ").append(error.pathString());
                }
                if (error.classification() != null) {
                    builder.append(" (").append(error.classification()).append(')');
                }
            }
            return builder.toString();
        }

        @SuppressWarnings("unchecked")
        private static List<ResponseError> errors(@Nullable Object errors) {
            if (!(errors instanceof List<?> list)) {
                return List.of();
            }
            List<ResponseError> result = new ArrayList<>(list.size());
            for (Object item : list) {
                Map<String, Object> error = item instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
                Object path = error.get("path");
                Object locations = error.get("locations");
                Object extensions = error.get("extensions");
                result.add(new ResponseError(
                    String.valueOf(error.get("message")),
                    path instanceof List<?> segments ? (List<@Nullable Object>) segments : null,
                    locations instanceof List<?> l ? (List<Map<String, Object>>) l : List.of(),
                    extensions instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of()));
            }
            return List.copyOf(result);
        }
    }

    private final class DefaultPath implements Path {

        private final String path;
        private final @Nullable Object value;

        DefaultPath(String path, @Nullable Object value) {
            this.path = path;
            this.value = value;
        }

        @Override
        @SuppressWarnings("java:S2583") // a test that is not null-marked may pass null
        public Path path(String relative) {
            if (relative == null) {
                throw invalidPath("null");
            }
            String current = path;
            Object at = value;
            for (String segment : segments(relative)) {
                boolean element = segment.startsWith("[");
                at = element ? element(at, index(segment, relative)) : field(at, segment);
                current += element || current.isEmpty() ? segment : "." + segment;
            }
            return new DefaultPath(current, at);
        }

        @Override
        public Path hasValue() {
            if (value == MISSING || value == null) {
                throw unexpected("a value", value == null ? null : "missing");
            }
            return this;
        }

        @Override
        public Path valueIsNull() {
            if (value != null) {
                throw unexpected("null", value == MISSING ? "missing" : value);
            }
            return this;
        }

        @Override
        public Path pathDoesNotExist() {
            if (value != MISSING) {
                throw unexpected("no value", value);
            }
            return this;
        }

        @Override
        public <T> Entity<T> entity(Class<T> type) {
            return entity(Argument.of(type));
        }

        @Override
        public <T> Entity<T> entity(Argument<T> type) {
            hasValue();
            return new DefaultEntity<>(this, convert(Objects.requireNonNull(value), type));
        }

        @Override
        public <T> EntityList<T> entityList(Class<T> elementType) {
            return entityList(Argument.of(elementType));
        }

        @Override
        public <T> EntityList<T> entityList(Argument<T> elementType) {
            hasValue();
            if (!(value instanceof List<?>)) {
                throw unexpected("a list", value);
            }
            return new DefaultEntityList<>(this, convert(value, Argument.listOf(elementType)));
        }

        private <T> T convert(Object value, Argument<T> type) {
            @Nullable T converted;
            try {
                converted = jsonMapper.readValueFromTree(jsonMapper.writeValueToTree(value), type);
            } catch (IOException | RuntimeException e) {
                throw fail("The value at " + describe() + " cannot be converted to " + type.getTypeString(true) + ": " + e.getMessage());
            }
            if (converted == null) {
                throw fail("The value at " + describe() + " is converted to null, and not to " + type.getTypeString(true));
            }
            return converted;
        }

        String describe() {
            return path.isEmpty() ? "the data" : "'" + path + "'";
        }

        AssertionError unexpected(String expected, @Nullable Object actual) {
            return fail("Expected " + expected + " at " + describe() + ", but it is " + actual);
        }

        private static @Nullable Object element(@Nullable Object value, int index) {
            return value instanceof List<?> list && index < list.size() ? list.get(index) : MISSING;
        }

        private static @Nullable Object field(@Nullable Object value, String name) {
            return value instanceof Map<?, ?> map && map.containsKey(name) ? map.get(name) : MISSING;
        }

        /**
         * Splits a path, such as {@code books[0].title}, into its field names and indexes. The whole
         * path must be read: a field name follows the start of the path or a dot, and an index or a
         * field name ends at the end of the path, a dot or an index.
         */
        private static List<String> segments(String path) {
            List<String> segments = new ArrayList<>();
            int start = 0;
            while (start < path.length()) {
                int end = path.charAt(start) == '[' ? endOfIndex(path, start) : endOfName(path, start);
                segments.add(path.substring(start, end));
                start = nextSegment(path, end);
            }
            return segments;
        }

        private static int endOfIndex(String path, int start) {
            int end = path.indexOf(']', start);
            if (end < 0) {
                throw invalidPath(path);
            }
            return end + 1;
        }

        private static int endOfName(String path, int start) {
            int end = start;
            while (end < path.length() && "[].".indexOf(path.charAt(end)) < 0) {
                end++;
            }
            if (end == start) {
                throw invalidPath(path);
            }
            return end;
        }

        /**
         * @return where the segment after the one that ends starts, or the length of the path
         */
        private static int nextSegment(String path, int end) {
            if (end == path.length() || path.charAt(end) == '[') {
                return end;
            }
            int next = end + 1;
            if (path.charAt(end) != '.' || next == path.length() || path.charAt(next) == '[') {
                throw invalidPath(path);
            }
            return next;
        }

        private static int index(String segment, String path) {
            int index;
            try {
                index = Integer.parseInt(segment.substring(1, segment.length() - 1));
            } catch (NumberFormatException e) {
                index = -1;
            }
            if (index < 0) {
                throw new IllegalArgumentException("Invalid index " + segment + " in the path: " + path);
            }
            return index;
        }

        private static IllegalArgumentException invalidPath(String path) {
            return new IllegalArgumentException("Invalid path: " + path);
        }
    }

    private record DefaultEntity<T>(DefaultPath path, T value) implements Entity<T> {

        @Override
        public Entity<T> isEqualTo(@Nullable Object expected) {
            if (!Objects.equals(value, expected)) {
                throw path.unexpected(String.valueOf(expected), value);
            }
            return this;
        }

        @Override
        public Entity<T> isNotEqualTo(@Nullable Object unexpected) {
            if (Objects.equals(value, unexpected)) {
                throw fail("Expected a value other than " + unexpected + " at " + path.describe());
            }
            return this;
        }

        @Override
        public Entity<T> satisfies(Consumer<T> assertion) {
            assertion.accept(value);
            return this;
        }

        @Override
        public T get() {
            return value;
        }
    }

    private record DefaultEntityList<T>(DefaultPath path, List<T> value) implements EntityList<T> {

        @Override
        public EntityList<T> hasSize(int size) {
            if (value.size() != size) {
                throw fail("Expected " + size + " elements at " + path.describe() + ", but there are " + value.size() + ": " + value);
            }
            return this;
        }

        @Override
        public EntityList<T> isNotEmpty() {
            if (value.isEmpty()) {
                throw fail("Expected elements at " + path.describe() + ", but the list is empty");
            }
            return this;
        }

        @Override
        @SafeVarargs
        public final EntityList<T> contains(T... elements) {
            List<T> missing = new ArrayList<>(Arrays.asList(elements));
            missing.removeAll(value);
            if (!missing.isEmpty()) {
                throw fail("The list at " + path.describe() + " does not contain " + missing + ": " + value);
            }
            return this;
        }

        @Override
        @SafeVarargs
        public final EntityList<T> containsExactly(T... elements) {
            if (!value.equals(Arrays.asList(elements))) {
                throw path.unexpected("exactly " + Arrays.asList(elements), value);
            }
            return this;
        }

        @Override
        public EntityList<T> satisfies(Consumer<List<T>> assertion) {
            assertion.accept(value);
            return this;
        }

        @Override
        public List<T> get() {
            return value;
        }
    }
}
