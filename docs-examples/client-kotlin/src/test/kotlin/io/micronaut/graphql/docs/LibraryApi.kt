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

import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Mutation
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Subscription
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux
import java.util.concurrent.ConcurrentHashMap

/**
 * The service that the client calls, in the same application for the tests.
 */
@GraphQLApi
class LibraryApi {

    private val books = ConcurrentHashMap(mapOf(
        "1" to Book("1", "Excession", 451),
        "2" to Book("2", "Ancillary Justice", 386)))

    @Query
    fun books(): List<Book> = books.values.sortedBy { it.id }

    @Query
    fun book(id: String): Book? = books[id]

    @Query
    fun closed(): String? = throw IllegalStateException("The library is closed")

    @Query
    fun items(): List<Any> = listOf(Book("1", "Excession", 451), Film("Alien", 117))

    @Mutation
    fun addBook(input: BookInput): Book {
        val book = Book((books.size + 1).toString(), input.title, input.pages)
        books[book.id] = book
        return book
    }

    @Subscription
    fun ticks(count: Int): Publisher<Int> = Flux.range(1, count)
}
