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
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import jakarta.inject.Singleton
import org.jspecify.annotations.Nullable

import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
// end::imports[]

// tag::clazz[]
/**
 * The books of the examples, in memory, as a Micronaut Data repository would give them.
 */
@Singleton
@CompileStatic
class BookRepository {

    private final List<Book> books = new CopyOnWriteArrayList<>([
            new Book("1", "Excession", Genre.SCIENCE_FICTION, LocalDate.of(1996, 1, 1), 120_000),
            new Book("2", "Wolf Hall", Genre.HISTORY, LocalDate.of(2009, 4, 30), 900_000),
            new Book("3", "Ancillary Justice", Genre.SCIENCE_FICTION, LocalDate.of(2013, 10, 1), 300_000)])
    private final AtomicInteger lastId = new AtomicInteger(books.size())

    List<Book> findAll() {
        books
    }

    Optional<Book> findById(String id) {
        Optional.ofNullable(books.find { it.id() == id })
    }

    Page<Book> findAll(Pageable pageable) {
        // a cursor past the end gives an empty page
        List<Book> content = pageable.offset >= books.size() ? [] : books.drop((int) pageable.offset).take(pageable.size)
        Page.of(content, pageable, (long) books.size())
    }

    Book save(String title, @Nullable Genre genre) {
        def book = new Book(String.valueOf(lastId.incrementAndGet()), title, genre, null, 0)
        books << book
        book
    }
}
// end::clazz[]
