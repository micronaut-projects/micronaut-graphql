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
import io.micronaut.graphql.annotation.Batched;
import io.micronaut.graphql.annotation.Field;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.Mutation;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.graphql.annotation.Source;
import org.jspecify.annotations.Nullable;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;
// end::imports[]

// tag::clazz[]
@GraphQLApi // <1>
public class LibraryApi {

    private final Map<String, Author> authors = Map.of(
            "banks", new Author("banks", "Iain M. Banks"),
            "leckie", new Author("leckie", "Ann Leckie"));
    private final Map<String, Book> books = new ConcurrentHashMap<>(Map.of(
            "1", new Book("1", "Excession", 451, "banks"),
            "2", new Book("2", "Ancillary Justice", 386, "leckie")));
    private final AtomicInteger lastId = new AtomicInteger(2);

    @Query // <2>
    public List<Book> books(@Nullable Integer first) {
        if (first != null && first < 0) {
            throw new IllegalArgumentException("first cannot be negative");
        }
        return books.values().stream()
                .sorted(Comparator.comparing(Book::id))
                .limit(first == null ? Long.MAX_VALUE : first)
                .toList();
    }

    @Query
    public @Nullable Book book(String id) {
        return books.get(id);
    }

    @Mutation
    public Book addBook(BookInput input) { // <3>
        if (!authors.containsKey(input.authorId())) {
            throw new IllegalArgumentException("No author has the id " + input.authorId());
        }
        Book book = new Book(String.valueOf(lastId.incrementAndGet()), input.title(), input.pages(), input.authorId());
        books.put(book.id(), book);
        return book;
    }

    @Field // <4>
    @Batched
    public Map<Book, Author> author(@Source List<Book> books) {
        return books.stream().collect(Collectors.toMap(Function.identity(), book -> authors.get(book.authorId())));
    }
    // end::clazz[]

    // tag::patch[]
    @Mutation
    public Book updateBook(String id, BookPatch patch) {
        if (patch.title().isNull() || patch.pages().isNull()) {
            throw new IllegalArgumentException("A book's title and pages cannot be null: omit them to keep them");
        }
        // atomically, so that a concurrent patch of the other field is not lost
        return books.compute(id, (key, book) -> {
            if (book == null) {
                throw new BookNotFoundException(id);
            }
            return new Book(id,
                    patch.title().orElse(book.title()), // an omitted value keeps the current one
                    patch.pages().orElse(book.pages()),
                    book.authorId());
        });
    }
    // end::patch[]
// tag::clazz[]
}
// end::clazz[]
