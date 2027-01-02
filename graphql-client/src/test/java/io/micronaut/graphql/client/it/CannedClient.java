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

import com.fasterxml.jackson.annotation.JsonInclude;
import io.micronaut.graphql.InputValue;
import io.micronaut.graphql.client.GraphQLResponse;
import io.micronaut.graphql.client.annotation.GraphQLClient;
import io.micronaut.graphql.client.annotation.GraphQLOperation;
import io.micronaut.graphql.client.annotation.GraphQLPath;
import io.micronaut.http.annotation.Header;
import io.micronaut.serde.annotation.Serdeable;
import org.jspecify.annotations.Nullable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.CompletionStage;

/**
 * A client of canned responses, without a schema.
 */
@GraphQLClient(value = "/", path = "/canned", schema = "")
@Header(name = "X-Client", value = "canned")
public interface CannedClient {

    @GraphQLOperation("query ($kind: String!) { value }")
    GraphQLResponse<String> response(String kind);

    @GraphQLOperation("query ($kind: String!) { value }")
    @Nullable String value(String kind);

    @GraphQLOperation("query ($kind: String!, $content: Base64, $input: BinaryInput) { value }")
    Map<String, Object> binary(String kind, byte[] content, BinaryInput input);

    @GraphQLOperation(value = "query ($kind: String!, $content: Base64, $input: BinaryInput) { value }", useGet = true)
    Map<String, Object> binaryViaGet(String kind, byte[] content, BinaryInput input);

    @GraphQLOperation("query ($kind: String!) { value }")
    byte[] content(String kind);

    @GraphQLOperation("mutation ($kind: String!) { value }")
    GraphQLResponse<String> mutate(String kind);

    @GraphQLOperation(value = "query ($kind: String!) { value }", useGet = true)
    @Nullable String valueViaGet(String kind);

    @GraphQLOperation("query ($kind: String!) { value }")
    @Header(name = "X-Method", value = "method-val")
    @Nullable Map<String, Object> withHeaders(String kind, @Header("X-Param") String param);

    @GraphQLOperation("query ($kind: String!) { id title ... @defer { detail } }")
    Flux<DeferredBook> deferred(String kind);

    @GraphQLOperation("query ($kind: String!) { id title ... @defer { detail } }")
    Flux<GraphQLResponse<DeferredBook>> deferredResponses(String kind);

    @GraphQLOperation("query ($kind: String!) { id title ... @defer { detail } }")
    DeferredBook deferredBlocking(String kind);

    @GraphQLOperation("query ($kind: String!) { id title ... @defer { detail } }")
    CompletionStage<DeferredBook> deferredStage(String kind);

    @GraphQLOperation("query ($kind: String!) { id title ... @defer { detail } }")
    Mono<DeferredBook> deferredMono(String kind);

    @GraphQLOperation("query ($kind: String!) { titles @stream(initialCount: 1) }")
    @GraphQLPath("titles")
    Flux<String> streamedTitles(String kind);

    @GraphQLOperation("query ($kind: String!) { books { id title ... @defer { detail } } }")
    @GraphQLPath("books")
    Flux<DeferredBook> deferredBooks(String kind);

    @GraphQLOperation("query ($kind: String!) { value }")
    @Nullable Integer number(String kind);

    @GraphQLOperation("query ($kind: String!) { value }")
    int count(String kind);

    @GraphQLOperation("query ($kind: String!, $count: Int = 10) { value }")
    @Nullable Map<String, Object> variables(String kind, OptionalInt count);

    @GraphQLOperation("query ($kind: String!, $counts: [Int], $titles: [String], $input: Counts, $map: Counts) { value }")
    @Nullable Map<String, Object> optionals(String kind, List<OptionalInt> counts, List<Optional<String>> titles, Counts input,
                                            Map<String, OptionalInt> map);

    @GraphQLOperation("query ($kind: String!, $input: Clearing, $tags: [String]) { value }")
    @Nullable Map<String, Object> clearing(String kind, Clearing input, List<String> tags);

    @GraphQLOperation(value = "query ($kind: String!, $input: Clearing, $tags: [String]) { value }", useGet = true)
    @Nullable Map<String, Object> clearingViaGet(String kind, Clearing input, List<String> tags);

    @GraphQLOperation("query ($kind: String!, $by: BookBy, $page: Page) { value }")
    @Nullable Map<String, Object> omittedNulls(String kind, BookBy by, Page page);

    @GraphQLOperation("query ($kind: String!, $title: String, $count: Int = 10, $input: BookPatch) { value }")
    Map<String, Object> inputValues(String kind, InputValue<String> title, InputValue<Integer> count, InputValue<BookPatch> input);

    @GraphQLOperation(value = "query ($kind: String!, $title: String, $count: Int = 10, $input: BookPatch) { value }", useGet = true)
    Map<String, Object> inputValuesViaGet(String kind, InputValue<String> title, InputValue<Integer> count, InputValue<BookPatch> input);

    @GraphQLOperation("query ($kind: String!, $input: BookPatch) { value }")
    Map<String, Object> patch(String kind, BookPatch input);

    /**
     * An input object that takes one field, as a {@code @oneOf} one does.
     *
     * @param id   the id
     * @param isbn the ISBN
     */
    @Serdeable
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record BookBy(@Nullable String id, @Nullable String isbn) {
    }

    /**
     * An input object whose limit has a default value.
     *
     * @param limit the limit
     * @param after a cursor
     */
    @Serdeable
    record Page(@JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Integer limit, @Nullable String after) {
    }

    /**
     * An input object that tells the fields to leave as they are from those to clear.
     *
     * @param title    the title
     * @param tags     a list
     * @param author   an input object, with such fields too
     * @param chapters a list of such input objects
     * @param note     a value that is always written, null included
     */
    @Serdeable
    record BookPatch(InputValue<String> title, InputValue<List<String>> tags, InputValue<AuthorPatch> author,
                     List<AuthorPatch> chapters, @Nullable String note) {
    }

    /**
     * An input object whose properties declare to write each value.
     *
     * @param name the name
     * @param born the year of birth
     */
    @Serdeable
    @JsonInclude(JsonInclude.Include.ALWAYS)
    record AuthorPatch(InputValue<String> name, InputValue<Integer> born) {
    }

    /**
     * An input with bytes.
     */
    @Serdeable
    record BinaryInput(byte[] content, List<byte[]> parts, List<Byte> numbers) {
    }

    /**
     * Progressive deferred result payload.
     *
     * @param id     id
     * @param title  title
     * @param detail deferred detail field
     */
    @Serdeable
    record DeferredBook(String id, String title, @Nullable String detail) {
    }

    /**
     * An input object with optional properties.
     *
     * @param count an optional int
     * @param title an optional string
     */
    @Serdeable
    record Counts(OptionalInt count, Optional<String> title) {
    }

    /**
     * An input object that clears its values.
     *
     * @param note     an empty string
     * @param tags     an empty list
     * @param subtitle null
     */
    @Serdeable
    record Clearing(String note, List<String> tags, @Nullable String subtitle) {
    }

    /**
     * Its subscriptions run over server-sent events.
     */
    @GraphQLClient(value = "/", path = "/canned", schema = "", subscriptionTransport = GraphQLClient.SubscriptionTransport.SSE)
    interface Sse {

        @GraphQLOperation("subscription ($kind: String!) { value }")
        Flux<String> values(String kind);
    }

    /**
     * Its subscriptions run over a WebSocket.
     */
    @GraphQLClient(value = "/", path = "/canned", webSocketPath = "/canned-ws", schema = "")
    interface WebSocket {

        @GraphQLOperation("subscription ($kind: String!) { value }")
        Flux<String> values(String kind);

        @GraphQLOperation("subscription ($kind: String!) { value }")
        Flux<GraphQLResponse<String>> responses(String kind);

        @GraphQLOperation("subscription ($kind: String!, $title: String, $input: BookPatch) { value }")
        Flux<Map<String, Object>> patches(String kind, InputValue<String> title, BookPatch input);
    }
}
