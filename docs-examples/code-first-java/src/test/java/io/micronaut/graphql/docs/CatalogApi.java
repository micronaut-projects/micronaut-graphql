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
import io.micronaut.data.model.Pageable;
import io.micronaut.graphql.annotation.Argument;
import io.micronaut.graphql.annotation.Batched;
import io.micronaut.graphql.annotation.ContextValue;
import io.micronaut.graphql.annotation.Field;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.GraphQLDeprecated;
import io.micronaut.graphql.annotation.GraphQLDescription;
import io.micronaut.graphql.annotation.GraphQLId;
import io.micronaut.graphql.annotation.Mutation;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.graphql.annotation.Source;
import io.micronaut.graphql.pagination.Connection;
import io.micronaut.graphql.pagination.DataConnections;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
// end::imports[]

// tag::clazz[]
@GraphQLApi
public class CatalogApi {

    private final BookRepository bookRepository;

    public CatalogApi(BookRepository bookRepository) {
        this.bookRepository = bookRepository;
    }

    @Query
    @GraphQLDescription("Lists the books, of one genre if given")
    public @NonNull List<@NonNull Book> books(@Nullable Genre genre) {
        return bookRepository.findAll().stream()
                .filter(book -> genre == null || book.genre() == genre)
                .toList();
    }

    @Query
    public Optional<Book> book(@GraphQLId @NonNull String id) {
        return bookRepository.findById(id);
    }

    // tag::page[]
    @Query
    public @NonNull Connection<Book> bookPage(@Nullable Integer first, @Nullable String after) {
        Pageable pageable = DataConnections.pageable(first, after);
        return DataConnections.of(bookRepository.findAll(pageable));
    }
    // end::page[]

    @Mutation
    public @NonNull Book addBook(@NonNull BookInput input) {
        return bookRepository.save(input.title(), input.genre());
    }

    @Field
    public @NonNull String summary(@Source Book book) {
        return book.title() + " (" + book.sold() + " sold)";
    }
    // end::clazz[]

    // tag::features[]
    @Query
    @GraphQLDeprecated("Use books instead")
    public @NonNull List<@NonNull Book> recentBooks(@Argument(defaultValue = "2") int limit,
                                                     @ContextValue @Nullable String tenant) {
        if (limit < 0) {
            throw new IllegalArgumentException("limit cannot be negative");
        }
        return bookRepository.findAll().stream().limit(limit).toList();
    }

    @Field(type = "Book")
    public @NonNull String label(@Source Book book) {
        return book.title();
    }
    // end::features[]

    // tag::batched[]
    @Field
    @Batched(maxBatchSize = 50)
    public Map<Book, Integer> salesRank(@Source List<Book> books) {
        List<Book> bySales = bookRepository.findAll().stream()
                .sorted(Comparator.comparingLong(Book::sold).reversed())
                .toList();
        return books.stream().collect(Collectors.toMap(Function.identity(), book -> bySales.indexOf(book) + 1));
    }
    // end::batched[]

    @Query
    public @NonNull List<@NonNull Novel> novels() {
        return List.of(new Novel("Dune"));
    }
// tag::clazz[]
}
// end::clazz[]
