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

import io.micronaut.context.annotation.Requires;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.GraphQLId;
import io.micronaut.graphql.annotation.Mutation;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.graphql.annotation.Subscription;
import io.micronaut.graphql.pagination.Connection;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;

import java.util.List;

@GraphQLApi
@Requires(property = "graal.api.mode", value = "codefirst")
public class BookApi {

    private final DbRepository repository;

    public BookApi(DbRepository repository) {
        this.repository = repository;
    }

    @Query
    public @Nullable Book bookById(@Nullable @GraphQLId String id) {
        return repository.findAllBooks().stream()
            .filter(book -> book.id().equals(id))
            .findFirst()
            .orElse(null);
    }

    @Query
    public List<Book> books(BookFilter filter) {
        return repository.findAllBooks().stream()
            .filter(book -> filter.ids().contains(book.id()))
            .filter(book -> filter.minPages() == null || book.pageCount() >= filter.minPages())
            .toList();
    }

    @Mutation
    public Book addBook(NewBook book) {
        return new Book("book-new", book.name(), book.pageCount(),
            new Author("author-new", book.author().firstName(), book.author().lastName()), null);
    }

    @Subscription
    public Publisher<Book> arrivals(int count) {
        return Flux.fromIterable(repository.findAllBooks()).take(count);
    }

    @Query
    public Connection<Book> bookPage(@Nullable Integer first, @Nullable String after) {
        return BookPages.page(repository.findAllBooks(), first, after);
    }
}
