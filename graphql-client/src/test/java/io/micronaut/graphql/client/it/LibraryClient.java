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

import io.micronaut.graphql.client.GraphQLResponse;
import io.micronaut.graphql.client.annotation.GraphQLClient;
import io.micronaut.graphql.client.annotation.GraphQLOperation;
import io.micronaut.graphql.client.annotation.GraphQLPath;
import io.micronaut.graphql.client.annotation.GraphQLVariable;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * A client of the test service, which runs in the same application.
 */
@GraphQLClient("/")
public interface LibraryClient {

    @GraphQLOperation("{ books { id title } }")
    List<BookTitle> books();

    @GraphQLOperation("query ($id: ID!) { book(id: $id) { id title pages genre author { name } } }")
    @Nullable Book book(String id);

    @GraphQLOperation(documentName = "library", operationName = "BookById")
    Optional<Book> bookById(@GraphQLVariable("id") String bookId);

    @GraphQLOperation(documentName = "library", operationName = "BookTitles")
    @GraphQLPath("books")
    Flux<BookTitle> titles();

    @GraphQLOperation("query ($id: ID!) { book(id: $id) { author { name } } }")
    @GraphQLPath("book.author")
    @Nullable Author author(String id);

    @GraphQLOperation("query ($title: String, $genre: Genre = FICTION) { search(title: $title, genre: $genre) { id title } }")
    List<BookTitle> search(@Nullable String title, @Nullable Genre genre);

    @GraphQLOperation("mutation ($input: BookInput!) { addBook(input: $input) { id title } }")
    BookTitle addBook(BookInput input);

    @GraphQLOperation("{ fail }")
    @Nullable String fail();

    @GraphQLOperation("{ fail books { title } }")
    GraphQLResponse<Map<String, Object>> partial();

    @GraphQLOperation("{ books { id title } }")
    CompletableFuture<List<BookTitle>> booksAsync();

    @GraphQLOperation("{ books { id title } }")
    Mono<List<BookTitle>> booksMono();

    @GraphQLOperation("{ books { id title } }")
    Publisher<BookTitle> booksPublisher();

    @GraphQLOperation("{ books { id } }")
    void touch();

    @GraphQLOperation("subscription ($count: Int!) { ticks(count: $count) }")
    Flux<Integer> ticks(int count);

    @GraphQLOperation("subscription ($count: Int!) { ticks(count: $count) }")
    Publisher<GraphQLResponse<Integer>> tickResponses(int count);

    @GraphQLOperation("subscription { failing }")
    Flux<Integer> failing();
}
