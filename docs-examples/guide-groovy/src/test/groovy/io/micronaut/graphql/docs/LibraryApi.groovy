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
import io.micronaut.graphql.annotation.Batched
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Mutation
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Source
import org.jspecify.annotations.Nullable

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
// end::imports[]

// tag::clazz[]
@GraphQLApi // <1>
@CompileStatic
class LibraryApi {

    private final Map<String, Author> authors = [
            banks : new Author("banks", "Iain M. Banks"),
            leckie: new Author("leckie", "Ann Leckie")].asImmutable()
    private final Map<String, Book> books = new ConcurrentHashMap<>([
            "1": new Book("1", "Excession", 451, "banks"),
            "2": new Book("2", "Ancillary Justice", 386, "leckie")])
    private final AtomicInteger lastId = new AtomicInteger(2)

    @Query // <2>
    List<Book> books(@Nullable Integer first) {
        if (first != null && first < 0) {
            throw new IllegalArgumentException("first cannot be negative")
        }
        def sorted = books.values().toSorted { it.id() }
        first == null ? sorted : sorted.take(first)
    }

    @Query
    @Nullable Book book(String id) {
        books[id]
    }

    @Mutation
    Book addBook(BookInput input) { // <3>
        if (!authors.containsKey(input.authorId())) {
            throw new IllegalArgumentException("No author has the id " + input.authorId())
        }
        def book = new Book(String.valueOf(lastId.incrementAndGet()), input.title(), input.pages(), input.authorId())
        books[book.id()] = book
        book
    }

    @Field // <4>
    @Batched
    Map<Book, Author> author(@Source List<Book> books) {
        books.collectEntries { book -> [book, authors[book.authorId()]] }
    }
    // end::clazz[]

    // tag::patch[]
    @Mutation
    Book updateBook(String id, BookPatch patch) {
        if (patch.title().isNull() || patch.pages().isNull()) {
            throw new IllegalArgumentException("A book's title and pages cannot be null: omit them to keep them")
        }
        // atomically, so that a concurrent patch of the other field is not lost
        books.compute(id) { String key, Book book ->
            if (book == null) {
                throw new BookNotFoundException(id)
            }
            new Book(id,
                    patch.title().orElse(book.title()), // an omitted value keeps the current one
                    patch.pages().orElse(book.pages()),
                    book.authorId())
        }
    }
    // end::patch[]
// tag::clazz[]
}
// end::clazz[]
