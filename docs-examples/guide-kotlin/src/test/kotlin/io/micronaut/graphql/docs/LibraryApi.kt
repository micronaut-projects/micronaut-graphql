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
import io.micronaut.graphql.annotation.Batched
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Mutation
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Source
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
// end::imports[]

// tag::clazz[]
@GraphQLApi // <1>
class LibraryApi {

    private val authors = mapOf(
        "banks" to Author("banks", "Iain M. Banks"),
        "leckie" to Author("leckie", "Ann Leckie"))
    private val books = ConcurrentHashMap(mapOf(
        "1" to Book("1", "Excession", 451, "banks"),
        "2" to Book("2", "Ancillary Justice", 386, "leckie")))
    private val lastId = AtomicInteger(2)

    @Query // <2>
    fun books(first: Int?): List<Book> {
        require(first == null || first >= 0) { "first cannot be negative" }
        return books.values.sortedBy { it.id }.take(first ?: Int.MAX_VALUE)
    }

    @Query
    fun book(id: String): Book? = books[id]

    @Mutation
    fun addBook(input: BookInput): Book { // <3>
        require(input.authorId in authors) { "No author has the id ${input.authorId}" }
        val book = Book(lastId.incrementAndGet().toString(), input.title, input.pages, input.authorId)
        books[book.id] = book
        return book
    }

    @Field // <4>
    @Batched
    fun author(@Source books: List<Book>): Map<Book, Author> =
        books.associateWith { authors.getValue(it.authorId) }
    // end::clazz[]

    // tag::patch[]
    @Mutation
    fun updateBook(id: String, patch: BookPatch): Book {
        if (patch.title.isNull || patch.pages.isNull) {
            throw IllegalArgumentException("A book's title and pages cannot be null: omit them to keep them")
        }
        // atomically, so that a concurrent patch of the other field is not lost
        return books.compute(id) { _, book ->
            if (book == null) {
                throw BookNotFoundException(id)
            }
            Book(id,
                patch.title.orElse(book.title)!!, // an omitted value keeps the current one
                patch.pages.orElse(book.pages)!!,
                book.authorId)
        }!!
    }
    // end::patch[]
// tag::clazz[]
}
// end::clazz[]
