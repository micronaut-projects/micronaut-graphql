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
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import jakarta.inject.Singleton
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
// end::imports[]

// tag::clazz[]
/**
 * The books of the examples, in memory, as a Micronaut Data repository would give them.
 */
@Singleton
class BookRepository {

    private val books = CopyOnWriteArrayList(listOf(
        Book("1", "Excession", Genre.SCIENCE_FICTION, LocalDate.of(1996, 1, 1), 120_000),
        Book("2", "Wolf Hall", Genre.HISTORY, LocalDate.of(2009, 4, 30), 900_000),
        Book("3", "Ancillary Justice", Genre.SCIENCE_FICTION, LocalDate.of(2013, 10, 1), 300_000)))
    private val lastId = AtomicInteger(books.size)

    fun findAll(): List<Book> = books

    fun findById(id: String): Book? = books.find { it.id == id }

    fun findAll(pageable: Pageable): Page<Book> {
        // a cursor past the end gives an empty page
        val content = if (pageable.offset >= books.size) emptyList() else books.drop(pageable.offset.toInt()).take(pageable.size)
        return Page.of(content, pageable, books.size.toLong())
    }

    fun save(title: String, genre: Genre?): Book {
        val book = Book(lastId.incrementAndGet().toString(), title, genre, null, 0)
        books.add(book)
        return book
    }
}
// end::clazz[]
