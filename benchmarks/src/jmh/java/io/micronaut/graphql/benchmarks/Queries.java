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
package io.micronaut.graphql.benchmarks;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The documents of the benchmarks, and the data each returns, computed from the definition of
 * the data rather than by the code under test: book {@code bN} has the title {@code Book N},
 * {@code 100 + N} pages, the other scalars of {@link #bookScalars(int)} and the author
 * {@code a(N % 100)}, whose name is {@code Author (N % 100)}.
 */
final class Queries {

    /**
     * One root field that returns a constant.
     */
    static final String TRIVIAL = "{ ping }";

    /**
     * Three levels, without batched fields, so that it runs on a GraphQL instance with no data
     * loader registry: 10 authors, their 3 books each, with an argument on a resolver method.
     */
    static final String NESTED = "{ authors(first: 10) { id name booksNaive { id title summary(maxLength: 12) } } }";

    /**
     * A root field that fails, so that the executor maps the error.
     */
    static final String FAILING = "{ failing }";

    /**
     * Every kind of resolver: a root query with an argument, the properties of 100 books, a
     * resolver method with an argument on each, and a batched field.
     */
    static final String RESOLVERS = "{ books(first: 100) { id title pages summary(maxLength: 12) author { id name } } }";

    /**
     * The 100-item list: 100 books, each with its 10 scalar properties, read by the property
     * fetcher.
     */
    static final String LIST = "{ books(first: 100) { id title pages isbn year price rating language available publisher } }";

    /**
     * The 5 KB document: an operation as a client sends it, pretty-printed, that assembles a page
     * from {@value #LARGE_ALIASES} aliased {@code book(id:)} fields in three shapes, named fragments
     * nested in each other, field aliases, and a list of authors with their batched books. It is
     * at least {@value #LARGE_MIN_BYTES} bytes, which the class checks when it loads, so that it
     * cannot shrink unnoticed.
     */
    static final String LARGE;

    /**
     * The smallest size of {@link #LARGE} in UTF-8 bytes: 4.5 KB.
     */
    static final int LARGE_MIN_BYTES = 4608;

    private static final int AUTHORS = 100;
    private static final String[] LANGUAGES = {"en", "fr", "de"};
    private static final int LARGE_ALIASES = 39;
    private static final int LARGE_TOP_AUTHORS = 5;

    static {
        StringBuilder large = new StringBuilder("query LibraryDashboard {\n");
        for (int i = 0; i < LARGE_ALIASES; i++) {
            int book = largeBook(i);
            large.append("  book").append(book).append(": book(id: \"b").append(book).append("\") {\n");
            switch (i % 3) {
                case 0 -> large.append("""
                            ...BookCard
                            pages
                            publisher
                            blurb: summary(maxLength: 40)
                            author {
                              ...AuthorCard
                            }
                        """);
                case 1 -> large.append("""
                            ...BookDetail
                        """);
                default -> large.append("""
                            ...BookCard
                            price
                            available
                            author {
                              ...AuthorCard
                              otherBooks: books {
                                ...BookCard
                              }
                            }
                        """);
            }
            large.append("  }\n");
        }
        large.append("  topAuthors: authors(first: ").append(LARGE_TOP_AUTHORS).append(") {\n").append("""
                    ...AuthorCard
                    books {
                      ...BookCard
                      year
                      rating
                    }
                  }
                }

                fragment BookCard on Book {
                  bookId: id
                  title
                }

                fragment BookDetail on Book {
                  ...BookCard
                  pages
                  isbn
                  year
                  price
                  rating
                  language
                  available
                  publisher
                  teaser: summary(maxLength: 12)
                  author {
                    ...AuthorCard
                  }
                }

                fragment AuthorCard on Author {
                  authorId: id
                  name
                }
                """);
        LARGE = large.toString();
        int size = LARGE.getBytes(StandardCharsets.UTF_8).length;
        if (size < LARGE_MIN_BYTES) {
            throw new IllegalStateException("The large document is " + size + " bytes, less than " + LARGE_MIN_BYTES);
        }
    }

    private Queries() {
    }

    /**
     * @param field the field of the authors' books: {@code books} or {@code booksNaive}
     * @return the 100 authors, each with its books
     */
    static String authorsWithBooks(String field) {
        return "{ authors(first: 100) { id name " + field + " { id title } } }";
    }

    static Map<String, Object> trivialData() {
        return Map.of("ping", "pong");
    }

    static Map<String, Object> failingData() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("failing", null);
        return data;
    }

    static Map<String, Object> nestedData() {
        List<Object> authors = new ArrayList<>();
        for (int a = 0; a < 10; a++) {
            List<Object> books = new ArrayList<>();
            for (int b = a; b < 300; b += AUTHORS) {
                books.add(Map.of("id", "b" + b, "title", "Book " + b, "summary", summary(b, 12)));
            }
            authors.add(Map.of("id", "a" + a, "name", "Author " + a, "booksNaive", books));
        }
        return Map.of("authors", authors);
    }

    /**
     * @return the data of {@link #LIST}: the properties of each book, so that a fetcher that reads
     * one property for another fails the check
     */
    static Map<String, Object> listData() {
        List<Object> books = new ArrayList<>();
        for (int b = 0; b < 100; b++) {
            books.add(bookScalars(b));
        }
        return Map.of("books", books);
    }

    /**
     * @param book the number of a book
     * @return its 10 scalar properties, in the order of {@link #LIST}
     */
    static Map<String, Object> bookScalars(int book) {
        Map<String, Object> scalars = new LinkedHashMap<>();
        scalars.put("id", "b" + book);
        scalars.put("title", "Book " + book);
        scalars.put("pages", 100 + book);
        scalars.put("isbn", "978-0-" + (10000 + book));
        scalars.put("year", 1950 + book % 70);
        scalars.put("price", 5.5 + book % 40);
        scalars.put("rating", 1.0 + (book % 9) * 0.5);
        scalars.put("language", LANGUAGES[book % 3]);
        scalars.put("available", book % 4 != 0);
        scalars.put("publisher", "Publisher " + book % 7);
        return scalars;
    }

    static Map<String, Object> resolversData() {
        return Map.of("books", books(100));
    }

    static Map<String, Object> largeData() {
        Map<String, Object> data = new LinkedHashMap<>();
        for (int i = 0; i < LARGE_ALIASES; i++) {
            int book = largeBook(i);
            Map<String, Object> fields = bookCard(book);
            switch (i % 3) {
                case 0 -> {
                    fields.put("pages", 100 + book);
                    fields.put("publisher", bookScalars(book).get("publisher"));
                    fields.put("blurb", summary(book, 40));
                    fields.put("author", authorCard(book % AUTHORS));
                }
                case 1 -> {
                    Map<String, Object> scalars = bookScalars(book);
                    scalars.remove("id");
                    scalars.remove("title");
                    fields.putAll(scalars);
                    fields.put("teaser", summary(book, 12));
                    fields.put("author", authorCard(book % AUTHORS));
                }
                default -> {
                    fields.put("price", bookScalars(book).get("price"));
                    fields.put("available", bookScalars(book).get("available"));
                    Map<String, Object> author = authorCard(book % AUTHORS);
                    List<Object> otherBooks = new ArrayList<>();
                    for (int b = book % AUTHORS; b < 300; b += AUTHORS) {
                        otherBooks.add(bookCard(b));
                    }
                    author.put("otherBooks", otherBooks);
                    fields.put("author", author);
                }
            }
            data.put("book" + book, fields);
        }
        List<Object> authors = new ArrayList<>();
        for (int a = 0; a < LARGE_TOP_AUTHORS; a++) {
            Map<String, Object> author = authorCard(a);
            List<Object> books = new ArrayList<>();
            for (int b = a; b < 300; b += AUTHORS) {
                Map<String, Object> book = bookCard(b);
                book.put("year", bookScalars(b).get("year"));
                book.put("rating", bookScalars(b).get("rating"));
                books.add(book);
            }
            author.put("books", books);
            authors.add(author);
        }
        data.put("topAuthors", authors);
        return data;
    }

    /**
     * @param alias the index of an alias of {@link #LARGE}
     * @return the number of the book it reads: spread over the 300 books
     */
    private static int largeBook(int alias) {
        return alias * 7 % 300;
    }

    private static Map<String, Object> bookCard(int book) {
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("bookId", "b" + book);
        card.put("title", "Book " + book);
        return card;
    }

    private static Map<String, Object> authorCard(int author) {
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("authorId", "a" + author);
        card.put("name", "Author " + author);
        return card;
    }

    /**
     * @param field the field of the authors' books
     * @return the data of {@link #authorsWithBooks(String)}
     */
    static Map<String, Object> authorsWithBooksData(String field) {
        List<Object> authors = new ArrayList<>();
        for (int a = 0; a < AUTHORS; a++) {
            List<Object> books = new ArrayList<>();
            for (int b = a; b < 300; b += AUTHORS) {
                books.add(Map.of("id", "b" + b, "title", "Book " + b));
            }
            authors.add(Map.of("id", "a" + a, "name", "Author " + a, field, books));
        }
        return Map.of("authors", authors);
    }

    private static List<Object> books(int count) {
        List<Object> books = new ArrayList<>();
        for (int b = 0; b < count; b++) {
            books.add(Map.of(
                    "id", "b" + b,
                    "title", "Book " + b,
                    "pages", 100 + b,
                    "summary", summary(b, 12),
                    "author", Map.of("id", "a" + (b % AUTHORS), "name", "Author " + (b % AUTHORS))));
        }
        return books;
    }

    private static String summary(int book, int maxLength) {
        String summary = "Book " + book + " (" + (100 + book) + " pages)";
        return summary.length() <= maxLength ? summary : summary.substring(0, maxLength);
    }
}
