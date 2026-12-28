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

import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.http.sse.Event;
import io.micronaut.json.JsonMapper;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Answers GraphQL requests with canned responses, chosen by the variable {@code kind}.
 */
@Controller("/canned")
public class CannedApi {

    private final JsonMapper jsonMapper;
    private final Set<String> registeredHashes = ConcurrentHashMap.newKeySet();
    private final AtomicInteger apqRequests = new AtomicInteger();
    private final List<String> apqLog = new CopyOnWriteArrayList<>();
    private final AtomicInteger cancelledStreams = new AtomicInteger();
    private final Queue<String> persistedQueryAnswers = new ConcurrentLinkedQueue<>();

    CannedApi(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @Get(produces = {MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM})
    HttpResponse<?> getRespond(@Nullable @QueryValue String query,
                                    @Nullable @QueryValue String operationName,
                                    @Nullable @QueryValue String variables,
                                    @Nullable @QueryValue String extensions,
                                    HttpHeaders headers) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (query != null) {
            body.put("query", query);
        }
        if (operationName != null) {
            body.put("operationName", operationName);
        }
        if (variables != null) {
            body.put("variables", readMap(variables));
        }
        if (extensions != null) {
            body.put("extensions", readMap(extensions));
        }
        return handle(body, headers, "GET");
    }

    @Post(consumes = MediaType.APPLICATION_JSON, produces = {MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM})
    HttpResponse<?> respond(@Body Map<String, Object> body, HttpHeaders headers) {
        return handle(body, headers, "POST");
    }

    int getApqRequests() {
        return apqRequests.get();
    }

    /**
     * @return each request with a persisted query: its method, and whether it had the document
     */
    List<String> getApqLog() {
        return apqLog;
    }

    /**
     * Answers the requests with a persisted query with the given responses, in turn, and with the last one from then on.
     */
    void answerPersistedQueries(String... answers) {
        persistedQueryAnswers.addAll(List.of(answers));
    }

    /**
     * @return the event streams whose client closed the connection
     */
    int getCancelledStreams() {
        return cancelledStreams.get();
    }

    private HttpResponse<?> handle(Map<String, Object> body, HttpHeaders headers, String httpMethod) {
        if (body.get("extensions") instanceof Map<?, ?> ext
            && ext.get("persistedQuery") instanceof Map<?, ?> pq) {
            apqRequests.incrementAndGet();
            String hash = String.valueOf(pq.get("sha256Hash"));
            Object query = body.get("query");
            apqLog.add(httpMethod + (query != null ? " with document" : " hash only"));
            if (!persistedQueryAnswers.isEmpty()) {
                return json(persistedQueryAnswers.size() > 1 ? persistedQueryAnswers.remove() : persistedQueryAnswers.element());
            }
            if (query != null) {
                registeredHashes.add(hash);
            } else if (!registeredHashes.contains(hash) && isKind(body, "apq-code-only")) {
                // a service that only the code identifies, with a message of its own
                return json("{\"errors\":[{\"message\":\"The persisted document was not found\","
                    + "\"extensions\":{\"code\":\"PERSISTED_QUERY_NOT_FOUND\"}}]}");
            } else if (!registeredHashes.contains(hash) && isKind(body, "apq-partial")) {
                // an operation that ran in part, with a field error that has the name of a missing document
                return json("{\"data\":{\"value\":\"v\"},\"errors\":[{\"message\":\"PersistedQueryNotFound\",\"path\":[\"value\"]}]}");
            } else if (!registeredHashes.contains(hash) && isKind(body, "apq-null")) {
                // a mutation whose non-null field failed after its side effect, with a data of null
                return json("{\"data\":null,\"errors\":[{\"message\":\"PersistedQueryNotFound\",\"path\":[\"value\"],"
                    + "\"extensions\":{\"code\":\"PERSISTED_QUERY_NOT_FOUND\"}}]}");
            } else if (!registeredHashes.contains(hash)) {
                return json("{\"errors\":[{\"message\":\"PersistedQueryNotFound\",\"extensions\":{\"code\":\"PersistedQueryNotFound\"}}]}");
            }
        }
        Object kind = body.get("variables") instanceof Map<?, ?> variables ? variables.get("kind") : null;
        return switch (String.valueOf(kind)) {
            case "extensions" -> json("{\"data\":{\"value\":\"v\"},\"extensions\":{\"trace\":null}}");
            case "empty" -> json("{}");
            case "has-next-only" -> json("{\"hasNext\":false}");
            case "empty-errors" -> json("{\"errors\":[]}");
            case "errors-not-a-list" -> json("{\"errors\":{\"message\":\"m\"}}");
            case "error-without-message" -> json("{\"errors\":[{\"path\":[\"value\"]}]}");
            case "data-not-an-object" -> json("{\"data\":1}");
            case "partial" -> json("{\"data\":{\"value\":\"v\"},\"errors\":[{\"message\":\"m\",\"path\":[\"value\"]}]}");
            case "base64" -> json("{\"data\":{\"value\":\"Af4D\"}}");
            case "byte-numbers" -> json("{\"data\":{\"value\":[1,-2,3]}}");
            case "null-value" -> json("{\"data\":{\"value\":null}}");
            // the variables as they were sent, as JSON, so that their types are kept
            case "variables" -> json("{\"data\":{\"value\":" + write(body.get("variables")) + "}}");
            case "apq-code-only" -> json("{\"data\":{\"value\":\"registered\"}}");
            case "method" -> json("{\"data\":{\"value\":\"" + httpMethod + "\"}}");
            case "headers" -> {
                Map<String, String> echoed = new LinkedHashMap<>();
                // every value of a header, to see that a header is sent once
                echoed.put("X-Client", String.join(",", headers.getAll("X-Client")));
                echoed.put("X-Method", String.join(",", headers.getAll("X-Method")));
                echoed.put("X-Param", String.join(",", headers.getAll("X-Param")));
                echoed.put("X-Provider", headers.get("X-Provider"));
                yield json("{\"data\":{\"value\":" + write(echoed) + "}}");
            }
            case "defer-sse" -> events(
                "event: next\ndata: {\"data\":{\"id\":\"1\",\"title\":\"Initial\"},\"hasNext\":true}\n\n"
                    + "event: next\ndata: {\"incremental\":[{\"data\":{\"detail\":\"Deferred\"},\"path\":[]}],\"hasNext\":false}\n\n"
                    + "event: complete\ndata:\n\n");
            case "defer-sse-truncated" -> events(
                "event: next\ndata: {\"data\":{\"id\":\"1\",\"title\":\"Initial\"},\"hasNext\":true}\n\n");
            case "defer-sse-without-complete" -> events(
                "event: next\ndata: {\"data\":{\"id\":\"1\",\"title\":\"Initial\"},\"hasNext\":true}\n\n"
                    + "event: next\ndata: {\"incremental\":[{\"data\":{\"detail\":\"Deferred\"},\"path\":[]}],\"hasNext\":false}\n\n");
            // a stream that ends properly, though its last payload announced another
            case "defer-sse-incomplete" -> events(
                "event: next\ndata: {\"data\":{\"id\":\"1\",\"title\":\"Initial\"},\"hasNext\":true}\n\n"
                    + "event: complete\ndata:\n\n");
            // the last payload does not say whether another follows, as the one before it did
            case "defer-sse-unannounced" -> events(
                "event: next\ndata: {\"data\":{\"id\":\"1\",\"title\":\"Initial\"},\"hasNext\":true}\n\n"
                    + "event: next\ndata: {\"data\":{\"id\":\"1\",\"title\":\"Initial\"}}\n\n"
                    + "event: complete\ndata:\n\n");
            // a complete event without data, which a decoder that follows the specification drops
            case "defer-sse-complete-without-data" -> events(
                "event: next\ndata: {\"data\":{\"id\":\"1\",\"title\":\"Initial\",\"detail\":\"Whole\"}}\n\n"
                    + "event: complete\n\n");
            case "defer-sse-incomplete-without-data" -> events(
                "event: next\ndata: {\"data\":{\"id\":\"1\",\"title\":\"Initial\"},\"hasNext\":true}\n\n"
                    + "event: complete\n\n");
            case "defer-sse-empty" -> events("event: complete\ndata:\n\n");
            case "defer-sse-error" -> events(
                "event: next\ndata: {\"data\":{\"id\":\"1\",\"title\":\"Initial\"},\"hasNext\":true}\n\n"
                    + "event: next\ndata: {\"incremental\":[{\"data\":null,\"path\":[],\"errors\":[{\"message\":\"late\"}]}],\"hasNext\":false}\n\n"
                    + "event: complete\ndata:\n\n");
            case "defer-sse-errors" -> events(
                "event: next\ndata: {\"data\":{\"id\":\"1\",\"title\":\"Initial\"},\"errors\":[{\"message\":\"first\"}],\"hasNext\":true}\n\n"
                    + "event: next\ndata: {\"incremental\":[{\"data\":{\"detail\":\"Deferred\"},\"path\":[],\"errors\":[{\"message\":\"late\"}]}],\"hasNext\":false}\n\n"
                    + "event: complete\ndata:\n\n");
            case "stream-sse" -> events(
                "event: next\ndata: {\"data\":{\"titles\":[\"A\"]},\"hasNext\":true}\n\n"
                    + "event: next\ndata: {\"incremental\":[{\"items\":[\"B\",\"C\"],\"path\":[\"titles\",1]}],\"hasNext\":true}\n\n"
                    + "event: next\ndata: {\"incremental\":[{\"items\":[\"A\"],\"path\":[\"titles\",3]}],\"hasNext\":true}\n\n"
                    + "event: next\ndata: {\"hasNext\":false}\n\n"
                    + "event: complete\ndata:\n\n");
            case "defer-list-sse" -> events(
                "event: next\ndata: {\"data\":{\"books\":[{\"id\":\"1\",\"title\":\"A\"},{\"id\":\"2\",\"title\":\"B\"}]},\"hasNext\":true}\n\n"
                    + "event: next\ndata: {\"incremental\":[{\"data\":{\"detail\":\"a\"},\"path\":[\"books\",0]}],\"hasNext\":true}\n\n"
                    + "event: next\ndata: {\"incremental\":[{\"data\":{\"detail\":\"b\"},\"path\":[\"books\",1]}],\"hasNext\":false}\n\n"
                    + "event: complete\ndata:\n\n");
            case "defer-multipart" -> HttpResponse.ok(
                    "--graphql\r\nContent-Type: application/json\r\n\r\n"
                        + "{\"data\":{\"id\":\"1\",\"title\":\"Initial\"},\"hasNext\":true}\r\n"
                        + "--graphql\r\nContent-Type: application/json\r\n\r\n"
                        + "{\"incremental\":[{\"data\":{\"detail\":\"Multipart\"},\"path\":[]}],\"hasNext\":false}\r\n"
                        + "--graphql--\r\n")
                .contentType(MediaType.of("multipart/mixed;boundary=graphql"));
            case "defer-multipart-truncated" -> HttpResponse.ok(
                    "--graphql\r\nContent-Type: application/json\r\n\r\n"
                        + "{\"data\":{\"id\":\"1\",\"title\":\"Initial\"},\"hasNext\":true}\r\n"
                        + "--graphql\r\nContent-Type: application/json\r\n\r\n"
                        + "{\"incremental\":[{\"data\":{\"detail\":")
                .contentType(MediaType.of("multipart/mixed;boundary=graphql"));
            // a response that ends with its closing delimiter, though its last payload announced another
            case "defer-multipart-incomplete" -> HttpResponse.ok(
                    "--graphql\r\nContent-Type: application/json\r\n\r\n"
                        + "{\"data\":{\"id\":\"1\",\"title\":\"Initial\"},\"hasNext\":true}\r\n"
                        + "--graphql--\r\n")
                .contentType(MediaType.of("multipart/mixed;boundary=graphql"));
            case "defer-multipart-unannounced" -> HttpResponse.ok(
                    "--graphql\r\nContent-Type: application/json\r\n\r\n"
                        + "{\"data\":{\"id\":\"1\",\"title\":\"Initial\"},\"hasNext\":true}\r\n"
                        + "--graphql\r\nContent-Type: application/json\r\n\r\n"
                        + "{\"data\":{\"id\":\"1\",\"title\":\"Initial\"}}\r\n"
                        + "--graphql--\r\n")
                .contentType(MediaType.of("multipart/mixed;boundary=graphql"));
            // a response that is not delivered incrementally, in one part
            case "defer-multipart-whole" -> HttpResponse.ok(
                    "--graphql\r\nContent-Type: application/json\r\n\r\n"
                        + "{\"data\":{\"id\":\"1\",\"title\":\"Initial\",\"detail\":\"Whole\"}}\r\n"
                        + "--graphql--\r\n")
                .contentType(MediaType.of("multipart/mixed;boundary=graphql"));
            case "defer-multipart-empty" -> HttpResponse.ok("--graphql--\r\n")
                .contentType(MediaType.of("multipart/mixed;boundary=graphql"));
            case "defer-multipart-split" -> {
                // a boundary, a line break and a two-byte character each split between two chunks
                byte[] parts = ("--graphql\r\nContent-Type: application/json\r\n\r\n"
                    + "{\"data\":{\"id\":\"1\",\"title\":\"Initial\"},\"hasNext\":true}\r\n"
                    + "--graphql\r\nContent-Type: application/json\r\n\r\n"
                    + "{\"incremental\":[{\"data\":{\"detail\":\"M\u00e9lange\"},\"path\":[]}],\"hasNext\":false}\r\n"
                    + "--graphql--\r\n").getBytes(StandardCharsets.UTF_8);
                int second = indexOf(parts, "--graphql\r\nContent", 1) + 5;
                int accent = indexOf(parts, "M", 0) + 2;
                int lineBreak = indexOf(parts, "\r\n--graphql--", 0) + 1;
                yield HttpResponse.ok(Flux.just(
                        slice(parts, 0, second), slice(parts, second, accent), slice(parts, accent, lineBreak), slice(parts, lineBreak, parts.length))
                        .delayElements(Duration.ofMillis(20)))
                    .contentType(MediaType.of("multipart/mixed;boundary=graphql"));
            }
            case "defer-multipart-oversized" -> HttpResponse.ok(
                    "--graphql\r\nContent-Type: application/json\r\n\r\n"
                        + "{\"data\":{\"id\":\"" + "x".repeat(200_000) + "\"},\"hasNext\":false}\r\n"
                        + "--graphql--\r\n")
                .contentType(MediaType.of("multipart/mixed;boundary=graphql"));
            // the first part, with the delimiter that ends it, and then nothing
            case "defer-multipart-quiet" -> HttpResponse.ok(Flux.concat(
                    Flux.just(("--graphql\r\nContent-Type: application/json\r\n\r\n"
                        + "{\"data\":{\"id\":\"1\",\"title\":\"Initial\"},\"hasNext\":true}\r\n"
                        + "--graphql\r\n").getBytes(StandardCharsets.UTF_8)),
                    Flux.never()))
                .contentType(MediaType.of("multipart/mixed;boundary=graphql"));
            case "defer-sse-quiet" -> HttpResponse.ok(Flux.concat(
                    Flux.just(Event.of(Map.of("data", Map.of("id", "1", "title", "Initial"), "hasNext", true)).name("next")),
                    Flux.never()))
                .contentType(MediaType.TEXT_EVENT_STREAM_TYPE);
            case "secret" -> json("{\"data\":{\"value\":{\"secret\":\"s3cr3t-payload\"}}}");
            case "empty-event" -> events("event: next\ndata: {}\n\n");
            case "empty-errors-event" -> events("event: next\ndata: {\"errors\":[]}\n\n");
            case "data-not-an-object-event" -> events("event: next\ndata: {\"data\":[]}\n\n");
            case "event-that-is-not-json" -> events("event: next\ndata: {\"data\":sample}\n\n");
            case "defer-sse-not-json" -> events("event: next\ndata: {\"data\":sample,\"hasNext\":true}\n\n");
            case "defer-multipart-not-json" -> HttpResponse.ok(
                    "--graphql\r\nContent-Type: application/json\r\n\r\n{\"data\":sample,\"hasNext\":true}\r\n--graphql--\r\n")
                .contentType(MediaType.of("multipart/mixed;boundary=graphql"));
            // a part whose first line should be a header
            case "defer-multipart-without-headers" -> HttpResponse.ok(
                    "--graphql\r\n[\"sample\"]\r\n\r\n--graphql--\r\n")
                .contentType(MediaType.of("multipart/mixed;boundary=graphql"));
            case "complete-without-data" -> events("event: next\ndata: {\"data\":{\"value\":\"a\"}}\n\nevent: complete\n\n");
            case "truncated-events" -> events("event: next\ndata: {\"data\":{\"value\":\"a\"}}\n\n");
            case "quiet-events" -> HttpResponse.ok(Flux.concat(
                    Flux.just(next("a")),
                    Flux.just(next("b"), Event.of("").name("complete")).delaySequence(Duration.ofSeconds(3))))
                .contentType(MediaType.TEXT_EVENT_STREAM_TYPE);
            case "endless-events" -> HttpResponse.ok(Flux.concat(Flux.just(next("a")), Flux.never())
                    .doOnCancel(cancelledStreams::incrementAndGet))
                .contentType(MediaType.TEXT_EVENT_STREAM_TYPE);
            case "oversized-event" -> events("event: next\ndata: " + "x".repeat(200_000));
            default -> HttpResponse.badRequest();
        };
    }

    private static boolean isKind(Map<String, Object> body, String kind) {
        return body.get("variables") instanceof Map<?, ?> variables && kind.equals(variables.get("kind"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readMap(String json) {
        try {
            return jsonMapper.readValue(json, Map.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private String write(Object value) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static HttpResponse<String> json(String json) {
        return HttpResponse.ok(json).contentType(MediaType.APPLICATION_JSON_TYPE);
    }

    private static int indexOf(byte[] bytes, String text, int occurrence) {
        String body = new String(bytes, StandardCharsets.ISO_8859_1);
        int index = -1;
        for (int i = 0; i <= occurrence; i++) {
            index = body.indexOf(text, index + 1);
        }
        return index;
    }

    private static byte[] slice(byte[] bytes, int from, int to) {
        return java.util.Arrays.copyOfRange(bytes, from, to);
    }

    private static Event<?> next(String value) {
        return Event.of(Map.of("data", Map.of("value", value))).name("next");
    }

    private static HttpResponse<String> events(String events) {
        return HttpResponse.ok(events).contentType(MediaType.TEXT_EVENT_STREAM_TYPE);
    }
}
