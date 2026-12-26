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
import io.micronaut.graphql.annotation.Argument
import io.micronaut.graphql.annotation.Batched
import io.micronaut.graphql.annotation.ContextValue
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.GraphQLDeprecated
import io.micronaut.graphql.annotation.GraphQLDescription
import io.micronaut.graphql.annotation.GraphQLId
import io.micronaut.graphql.annotation.Mutation
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Source
import io.micronaut.graphql.pagination.Connection
import io.micronaut.graphql.pagination.DataConnections
// end::imports[]

// tag::clazz[]
@GraphQLApi
class CatalogApi(private val bookRepository: BookRepository) {

    @Query
    @GraphQLDescription("Lists the books, of one genre if given")
    fun books(genre: Genre?): List<Book> =
        bookRepository.findAll().filter { genre == null || it.genre == genre }

    @Query
    fun book(@GraphQLId id: String): Book? = bookRepository.findById(id)

    // tag::page[]
    @Query
    fun bookPage(first: Int?, after: String?): Connection<Book> {
        val pageable = DataConnections.pageable(first, after)
        return DataConnections.of(bookRepository.findAll(pageable))
    }
    // end::page[]

    @Mutation
    fun addBook(input: BookInput): Book = bookRepository.save(input.title, input.genre)

    @Field
    fun summary(@Source book: Book): String = "${book.title} (${book.sold} sold)"
    // end::clazz[]

    // tag::features[]
    @Query
    @GraphQLDeprecated("Use books instead")
    fun recentBooks(@Argument(defaultValue = "2") limit: Int,
                    @ContextValue tenant: String?): List<Book> {
        require(limit >= 0) { "limit cannot be negative" }
        return bookRepository.findAll().take(limit)
    }

    @Field(type = "Book")
    fun label(@Source book: Book): String = book.title
    // end::features[]

    // tag::batched[]
    @Field
    @Batched(maxBatchSize = 50)
    fun salesRank(@Source books: List<Book>): Map<Book, Int> {
        val bySales = bookRepository.findAll().sortedByDescending { it.sold }
        return books.associateWith { bySales.indexOf(it) + 1 }
    }
    // end::batched[]

    @Query
    fun novels(): List<Novel> = listOf(Novel("Dune"))
// tag::clazz[]
}
// end::clazz[]
