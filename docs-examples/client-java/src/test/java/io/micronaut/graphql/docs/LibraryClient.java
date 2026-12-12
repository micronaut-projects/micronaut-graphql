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
package io.micronaut.graphql.docs;

// tag::imports[]
import io.micronaut.graphql.client.GraphQLResponse;
import io.micronaut.graphql.client.annotation.GraphQLClient;
import io.micronaut.graphql.client.annotation.GraphQLOperation;
import io.micronaut.graphql.client.annotation.GraphQLPath;
import io.micronaut.graphql.client.annotation.GraphQLVariable;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;

import java.util.List;
import java.util.concurrent.CompletableFuture;
// end::imports[]

// tag::clazz[]
@GraphQLClient("library") // <1>
public interface LibraryClient {

    @GraphQLOperation("{ books { id title pages } }") // <2>
    List<Book> books();

    @GraphQLOperation("query ($id: ID!) { book(id: $id) { id title pages } }") // <3>
    @Nullable Book book(String id);
// end::clazz[]

    // tag::document[]
    @GraphQLOperation(documentName = "bookById") // <1>
    @Nullable Book bookById(@GraphQLVariable("id") String bookId); // <2>
    // end::document[]

    // tag::path[]
    @GraphQLOperation("query ($id: ID!) { book(id: $id) { title } }")
    @GraphQLPath("book.title")
    @Nullable String title(String id);
    // end::path[]

    // tag::mutation[]
    @GraphQLOperation("mutation ($input: BookInput!) { addBook(input: $input) { id title pages } }")
    Book addBook(BookInput input);
    // end::mutation[]

    // tag::response[]
    @GraphQLOperation("{ closed books { id title pages } }")
    @GraphQLPath("books")
    List<Book> booksOfClosedLibraryOrFail(); // <1>

    @GraphQLOperation("{ closed books { id title pages } }")
    @GraphQLPath("books")
    GraphQLResponse<List<Book>> booksOfClosedLibrary(); // <2>
    // end::response[]

    // tag::async[]
    @GraphQLOperation("{ books { id title pages } }")
    CompletableFuture<List<Book>> booksAsync();
    // end::async[]

    // tag::subscription[]
    @GraphQLOperation("subscription ($count: Int!) { ticks(count: $count) }")
    Publisher<Integer> ticks(int count);
    // end::subscription[]
// tag::clazz[]
}
// end::clazz[]
