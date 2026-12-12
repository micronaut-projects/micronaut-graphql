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
package io.micronaut.graphql.benchmarks.codefirst;

import org.jspecify.annotations.Nullable;
import org.openjdk.jmh.infra.Blackhole;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The same data and backend as the schema-first module's {@code Library}, with the code-first
 * types: the two modules cannot share types, since the code-first schema is generated from them.
 */
public final class Library {

    /**
     * The property that selects the API of a benchmark's application context.
     */
    public static final String API_PROPERTY = "benchmark.api";

    private static final int AUTHORS = 100;
    private static final int BOOKS_PER_AUTHOR = 3;
    private static final List<Author> AUTHOR_LIST = new ArrayList<>(AUTHORS);
    private static final List<Book> BOOK_LIST = new ArrayList<>(AUTHORS * BOOKS_PER_AUTHOR);
    private static final Map<String, Author> AUTHORS_BY_ID = new HashMap<>();
    private static final Map<String, Book> BOOKS_BY_ID = new HashMap<>();
    private static final Map<String, List<Book>> BOOKS_BY_AUTHOR = new HashMap<>();
    private static final AtomicLong BACKEND_CALLS = new AtomicLong();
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

    static List<Book> books(@Nullable Integer first) {
        return first == null || first >= BOOK_LIST.size() ? BOOK_LIST : BOOK_LIST.subList(0, Math.max(0, first));
    }

    static List<Author> authors(@Nullable Integer first) {
        return first == null || first >= AUTHOR_LIST.size() ? AUTHOR_LIST : AUTHOR_LIST.subList(0, Math.max(0, first));
    }

    static @Nullable Book book(String id) {
        return BOOKS_BY_ID.get(id);
    }

    static String summary(Book book, @Nullable Integer maxLength) {
        String summary = book.title() + " (" + book.pages() + " pages)";
        return maxLength == null || summary.length() <= maxLength ? summary : summary.substring(0, maxLength);
    }

    static Map<String, Author> loadAuthors(Collection<String> ids) {
        backendCall();
        Map<String, Author> authors = new LinkedHashMap<>();
        for (String id : ids) {
            authors.put(id, AUTHORS_BY_ID.get(id));
        }
        return authors;
    }

    static Map<String, List<Book>> loadBooks(Collection<String> authorIds) {
        backendCall();
        Map<String, List<Book>> books = new LinkedHashMap<>();
        for (String id : authorIds) {
            books.put(id, BOOKS_BY_AUTHOR.getOrDefault(id, List.of()));
        }
        return books;
    }

    /**
     * @return the number of backend calls made so far
     */
    public static long backendCalls() {
        return BACKEND_CALLS.get();
    }

    /**
     * @param tokens the CPU work of a backend call, in {@link Blackhole#consumeCPU(long)} tokens
     */
    public static void setCallCost(long tokens) {
        callCost = tokens;
    }

    private static void backendCall() {
        BACKEND_CALLS.incrementAndGet();
        long tokens = callCost;
        if (tokens > 0) {
            Blackhole.consumeCPU(tokens);
        }
    }
}
