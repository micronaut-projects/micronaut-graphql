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
package io.micronaut.graphql.benchmarks.schemafirst;

import org.jspecify.annotations.Nullable;
import org.openjdk.jmh.infra.Blackhole;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The data of the benchmarks, and the backend that loads it: {@value #AUTHORS} authors, each with
 * {@value #BOOKS_PER_AUTHOR} books. Book {@code bN} is written by author {@code a(N % AUTHORS)}.
 *
 * <p>The methods that look up related data stand for calls to a backend, such as a database: each
 * costs {@link #setCallCost(long) a configurable amount of CPU}, so that the N+1 benchmark can show
 * what batching saves when a call is not free, and is counted by the request's
 * {@link BackendCalls}, if it has one.</p>
 */
public final class Library {

    /**
     * The property that selects the API of a benchmark's application context: {@code schema-first},
     * {@code hand-written} or {@code code-first}.
     */
    public static final String API_PROPERTY = "benchmark.api";

    /**
     * The number of authors.
     */
    public static final int AUTHORS = 100;

    /**
     * The number of books of each author.
     */
    public static final int BOOKS_PER_AUTHOR = 3;

    private static final List<Author> AUTHOR_LIST = new ArrayList<>(AUTHORS);
    private static final List<Book> BOOK_LIST = new ArrayList<>(AUTHORS * BOOKS_PER_AUTHOR);
    private static final Map<String, Author> AUTHORS_BY_ID = new HashMap<>();
    private static final Map<String, Book> BOOKS_BY_ID = new HashMap<>();
    private static final Map<String, List<Book>> BOOKS_BY_AUTHOR = new HashMap<>();
    private static volatile long callCost;

    static {
        for (int i = 0; i < AUTHORS; i++) {
            Author author = new Author("a" + i, "Author " + i);
            AUTHOR_LIST.add(author);
            AUTHORS_BY_ID.put(author.id(), author);
        }
        for (int i = 0; i < AUTHORS * BOOKS_PER_AUTHOR; i++) {
            Book book = new Book("b" + i, "Book " + i, 100 + i, "a" + (i % AUTHORS));
            BOOK_LIST.add(book);
            BOOKS_BY_ID.put(book.id(), book);
            BOOKS_BY_AUTHOR.computeIfAbsent(book.authorId(), id -> new ArrayList<>()).add(book);
        }
    }

    private Library() {
    }

    /**
     * @param first the number of books, or {@code null} for all
     * @return the first books
     */
    public static List<Book> books(@Nullable Integer first) {
        return first == null || first >= BOOK_LIST.size() ? BOOK_LIST : BOOK_LIST.subList(0, Math.max(0, first));
    }

    /**
     * @param first the number of authors, or {@code null} for all
     * @return the first authors
     */
    public static List<Author> authors(@Nullable Integer first) {
        return first == null || first >= AUTHOR_LIST.size() ? AUTHOR_LIST : AUTHOR_LIST.subList(0, Math.max(0, first));
    }

    /**
     * @param id the id
     * @return the book, or {@code null}
     */
    public static @Nullable Book book(String id) {
        return BOOKS_BY_ID.get(id);
    }

    /**
     * @param book      a book
     * @param maxLength the maximum length, or {@code null} for no limit
     * @return the summary of the book
     */
    public static String summary(Book book, @Nullable Integer maxLength) {
        String summary = book.title() + " (" + book.pages() + " pages)";
        return maxLength == null || summary.length() <= maxLength ? summary : summary.substring(0, maxLength);
    }

    /**
     * One backend call that loads several authors.
     *
     * @param ids   the ids of the authors
     * @param calls the counter of the request's calls, if any
     * @return the authors, by id
     */
    public static Map<String, Author> loadAuthors(Collection<String> ids, @Nullable BackendCalls calls) {
        backendCall(calls);
        Map<String, Author> authors = new LinkedHashMap<>();
        for (String id : ids) {
            authors.put(id, AUTHORS_BY_ID.get(id));
        }
        return authors;
    }

    /**
     * One backend call that loads the books of several authors.
     *
     * @param authorIds the ids of the authors
     * @param calls     the counter of the request's calls, if any
     * @return the books of each author, by the author's id
     */
    public static Map<String, List<Book>> loadBooks(Collection<String> authorIds, @Nullable BackendCalls calls) {
        backendCall(calls);
        Map<String, List<Book>> books = new LinkedHashMap<>();
        for (String id : authorIds) {
            books.put(id, BOOKS_BY_AUTHOR.getOrDefault(id, List.of()));
        }
        return books;
    }

    /**
     * Sets the cost of each backend call.
     *
     * @param tokens the CPU work of a call, in {@link Blackhole#consumeCPU(long)} tokens; 0 for none
     */
    public static void setCallCost(long tokens) {
        callCost = tokens;
    }

    private static void backendCall(@Nullable BackendCalls calls) {
        if (calls != null) {
            calls.increment();
        }
        long tokens = callCost;
        if (tokens > 0) {
            Blackhole.consumeCPU(tokens);
        }
    }
}
