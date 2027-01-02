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
package example.micronaut;

import io.micronaut.graphql.client.annotation.GraphQLClient;
import io.micronaut.graphql.client.annotation.GraphQLOperation;
import io.micronaut.graphql.client.annotation.GraphQLPath;
import io.micronaut.serde.annotation.Serdeable;
import org.jspecify.annotations.Nullable;
import reactor.core.publisher.Flux;

import java.util.List;

@GraphQLClient("/")
interface BookClient {

    @GraphQLOperation("query ($filter: BookFilterInput!) { books(filter: $filter) { name pageCount author { firstName lastName } } }")
    List<ClientBook> books(Filter filter);

    @GraphQLOperation("query ($id: ID!) { bookById(id: $id) { name ... @defer { pageCount author { firstName lastName } } } }")
    Flux<DeferredBook> deferredBook(String id);

    @GraphQLOperation("query ($first: Int) { bookPage(first: $first) { edges { cursor } } }")
    @GraphQLPath("bookPage.edges")
    List<ClientEdge> page(@Nullable Integer first);

    @GraphQLOperation("mutation ($book: NewBookInput!) { addBook(book: $book) { name pageCount author { firstName lastName } } }")
    ClientBook addBook(ClientBook book);

    @GraphQLOperation("subscription ($count: Int!) { arrivals(count: $count) { name pageCount author { firstName lastName } } }")
    Flux<ClientBook> arrivals(int count);

    @GraphQLClient(value = "/", subscriptionTransport = GraphQLClient.SubscriptionTransport.SSE)
    interface Sse {

        @GraphQLOperation("subscription ($count: Int!) { arrivals(count: $count) { name pageCount author { firstName lastName } } }")
        Flux<ClientBook> arrivals(int count);
    }

    @Serdeable
    record Filter(List<String> ids, @Nullable Integer minPages) {
    }

    @Serdeable
    record ClientBook(String name, int pageCount, ClientAuthor author) {
    }

    @Serdeable
    record DeferredBook(String name, @Nullable Integer pageCount, @Nullable ClientAuthor author) {
    }

    @Serdeable
    record ClientAuthor(String firstName, String lastName) {
    }

    @Serdeable
    record ClientEdge(String cursor) {
    }
}
