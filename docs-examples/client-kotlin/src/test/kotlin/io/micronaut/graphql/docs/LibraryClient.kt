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
package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.graphql.client.GraphQLResponse
import io.micronaut.graphql.client.annotation.GraphQLClient
import io.micronaut.graphql.client.annotation.GraphQLOperation
import io.micronaut.graphql.client.annotation.GraphQLPath
import io.micronaut.graphql.client.annotation.GraphQLVariable
import kotlinx.coroutines.flow.Flow
import org.reactivestreams.Publisher
// end::imports[]

// tag::clazz[]
@GraphQLClient("library") // <1>
interface LibraryClient {

    @GraphQLOperation("{ books { id title pages } }") // <2>
    fun books(): List<Book>

    @GraphQLOperation("query (\$id: ID!) { book(id: \$id) { id title pages } }") // <3>
    fun book(id: String): Book?
// end::clazz[]

    // tag::document[]
    @GraphQLOperation(documentName = "bookById") // <1>
    fun bookById(@GraphQLVariable("id") bookId: String): Book? // <2>
    // end::document[]

    // tag::path[]
    @GraphQLOperation("query (\$id: ID!) { book(id: \$id) { title } }")
    @GraphQLPath("book.title")
    fun title(id: String): String?
    // end::path[]

    // tag::mutation[]
    @GraphQLOperation("mutation (\$input: BookInput!) { addBook(input: \$input) { id title pages } }")
    fun addBook(input: BookInput): Book
    // end::mutation[]

    // tag::response[]
    @GraphQLOperation("{ closed books { id title pages } }")
    @GraphQLPath("books")
    fun booksOfClosedLibraryOrFail(): List<Book> // <1>

    @GraphQLOperation("{ closed books { id title pages } }")
    @GraphQLPath("books")
    fun booksOfClosedLibrary(): GraphQLResponse<List<Book>> // <2>
    // end::response[]

    // tag::async[]
    @GraphQLOperation("{ books { id title pages } }")
    suspend fun booksAsync(): List<Book>
    // end::async[]

    // tag::subscription[]
    @GraphQLOperation("subscription (\$count: Int!) { ticks(count: \$count) }")
    fun ticks(count: Int): Publisher<Int>
    // end::subscription[]

    // tag::flow[]
    @GraphQLOperation("{ books { id title pages } }")
    fun booksFlow(): Flow<Book>

    @GraphQLOperation("subscription (\$count: Int!) { ticks(count: \$count) }")
    fun ticksFlow(count: Int): Flow<Int>
    // end::flow[]
// tag::clazz[]
}
// end::clazz[]
