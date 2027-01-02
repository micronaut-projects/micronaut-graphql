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

import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.Mutation;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.graphql.annotation.Subscription;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The service that the client calls, in the same application for the tests.
 */
@GraphQLApi
public class LibraryApi {

    private final Map<String, Book> books = new ConcurrentHashMap<>(Map.of(
            "1", new Book("1", "Excession", 451),
            "2", new Book("2", "Ancillary Justice", 386)));

    @Query
    public List<Book> books() {
        return books.values().stream().sorted(Comparator.comparing(Book::id)).toList();
    }

    @Query
    public @Nullable Book book(String id) {
        return books.get(id);
    }

    @Query
    public @Nullable String closed() {
        throw new IllegalStateException("The library is closed");
    }

    @Query
    public List<Object> items() {
        return List.of(new Book("1", "Excession", 451), new Film("Alien", 117));
    }

    @Mutation
    public Book addBook(BookInput input) {
        Book book = new Book(String.valueOf(books.size() + 1), input.title(), input.pages());
        books.put(book.id(), book);
        return book;
    }

    @Subscription
    public Publisher<Integer> ticks(int count) {
        return Flux.range(1, count);
    }
}
