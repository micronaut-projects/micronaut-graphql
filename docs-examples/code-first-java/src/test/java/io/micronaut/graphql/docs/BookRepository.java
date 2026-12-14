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
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
// end::imports[]

// tag::clazz[]
/**
 * The books of the examples, in memory, as a Micronaut Data repository would give them.
 */
@Singleton
public class BookRepository {

    private final List<Book> books = new CopyOnWriteArrayList<>(List.of(
            new Book("1", "Excession", Genre.SCIENCE_FICTION, LocalDate.of(1996, 1, 1), 120_000),
            new Book("2", "Wolf Hall", Genre.HISTORY, LocalDate.of(2009, 4, 30), 900_000),
            new Book("3", "Ancillary Justice", Genre.SCIENCE_FICTION, LocalDate.of(2013, 10, 1), 300_000)));
    private final AtomicInteger lastId = new AtomicInteger(books.size());

    List<Book> findAll() {
        return books;
    }

    Optional<Book> findById(String id) {
        return books.stream().filter(book -> book.id().equals(id)).findFirst();
    }

    Page<Book> findAll(Pageable pageable) {
        List<Book> content = new ArrayList<>();
        long offset = pageable.getOffset();
        // a cursor past the end gives an empty page
        for (long i = offset; i < books.size() && content.size() < pageable.getSize(); i++) {
            content.add(books.get((int) i));
        }
        return Page.of(content, pageable, (long) books.size());
    }

    Book save(String title, @Nullable Genre genre) {
        Book book = new Book(String.valueOf(lastId.incrementAndGet()), title, genre, null, 0);
        books.add(book);
        return book;
    }
}
// end::clazz[]
