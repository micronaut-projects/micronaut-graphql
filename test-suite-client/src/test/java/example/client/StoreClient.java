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
package example.client;

import io.micronaut.graphql.InputValue;
import io.micronaut.graphql.client.GraphQLResponse;
import io.micronaut.graphql.client.annotation.GraphQLClient;
import io.micronaut.graphql.client.annotation.GraphQLOperation;
import io.micronaut.serde.annotation.Serdeable;
import org.jspecify.annotations.Nullable;
import reactor.core.publisher.Flux;
import java.util.List;

/**
 * A client of the stub service, whose subscriptions run over a WebSocket.
 */
@GraphQLClient("/")
public interface StoreClient {

    @GraphQLOperation("query ($id: ID!) { book(id: $id) { id title tags } }")
    @Nullable Book book(String id);

    @GraphQLOperation("query ($id: ID!) { book(id: $id) { id title tags } }")
    GraphQLResponse<Book> bookResponse(String id);

    @GraphQLOperation("mutation ($input: BookInput!) { addBook(input: $input) { id title tags } }")
    Book addBook(BookInput input);

    @GraphQLOperation("mutation ($id: ID!, $patch: BookPatch!) { updateBook(id: $id, patch: $patch) }")
    String updateBook(String id, BookPatch patch);

    // __typename is added to what is sent
    @GraphQLOperation("{ items { ... on Book { title } ... on Film { minutes } } }")
    List<Item> items();

    @GraphQLOperation("{ fail }")
    @Nullable String fail();

    @GraphQLOperation("subscription ($count: Int!) { ticks(count: $count) }")
    Flux<Integer> ticks(int count);

    /**
     * The fields of a book to change.
     *
     * @param title    the title
     * @param subtitle the subtitle
     */
    @Serdeable
    record BookPatch(InputValue<String> title, InputValue<String> subtitle) {
    }

    /**
     * Its subscriptions run over server-sent events.
     */
    @GraphQLClient(value = "/", subscriptionTransport = GraphQLClient.SubscriptionTransport.SSE)
    interface Sse {

        @GraphQLOperation("subscription ($count: Int!) { ticks(count: $count) }")
        Flux<Integer> ticks(int count);
    }
}
