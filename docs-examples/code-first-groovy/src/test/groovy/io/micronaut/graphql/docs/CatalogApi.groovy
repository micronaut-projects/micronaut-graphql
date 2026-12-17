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
import groovy.transform.CompileStatic
import io.micronaut.data.model.Pageable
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
import org.jspecify.annotations.NonNull
import org.jspecify.annotations.Nullable
// end::imports[]

// tag::clazz[]
@GraphQLApi
@CompileStatic
class CatalogApi {

    private final BookRepository bookRepository

    CatalogApi(BookRepository bookRepository) {
        this.bookRepository = bookRepository
    }

    @Query
    @GraphQLDescription("Lists the books, of one genre if given")
    @NonNull List<@NonNull Book> books(@Nullable Genre genre) {
        bookRepository.findAll().findAll { genre == null || it.genre() == genre }
    }

    @Query
    Optional<Book> book(@GraphQLId @NonNull String id) {
        bookRepository.findById(id)
    }

    // tag::page[]
    @Query
    @NonNull Connection<Book> bookPage(@Nullable Integer first, @Nullable String after) {
        Pageable pageable = DataConnections.pageable(first, after)
        DataConnections.of(bookRepository.findAll(pageable))
    }
    // end::page[]

    @Mutation
    @NonNull Book addBook(@NonNull BookInput input) {
        bookRepository.save(input.title(), input.genre())
    }

    @Field
    @NonNull String summary(@Source Book book) {
        "${book.title()} (${book.sold()} sold)"
    }
    // end::clazz[]

    // tag::features[]
    @Query
    @GraphQLDeprecated("Use books instead")
    @NonNull List<@NonNull Book> recentBooks(@Argument(defaultValue = "2") int limit,
                                             @ContextValue @Nullable String tenant) {
        if (limit < 0) {
            throw new IllegalArgumentException("limit cannot be negative")
        }
        bookRepository.findAll().take(limit)
    }

    @Field(type = "Book")
    @NonNull String label(@Source Book book) {
        book.title()
    }
    // end::features[]

    // tag::batched[]
    @Field
    @Batched(maxBatchSize = 50)
    Map<Book, Integer> salesRank(@Source List<Book> books) {
        List<Book> bySales = bookRepository.findAll().toSorted { Book book -> -book.sold() }
        books.collectEntries(new LinkedHashMap<Book, Integer>()) { Book book -> [book, bySales.indexOf(book) + 1] }
    }
    // end::batched[]

    @Query
    @NonNull List<@NonNull Novel> novels() {
        [new Novel("Dune")]
    }
// tag::clazz[]
}
// end::clazz[]
