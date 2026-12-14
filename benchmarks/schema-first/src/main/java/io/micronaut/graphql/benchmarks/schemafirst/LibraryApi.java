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

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.NonBlocking;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.graphql.annotation.Batched;
import io.micronaut.graphql.annotation.Field;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.graphql.annotation.Source;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The API, bound by annotations to the SDL in {@code graphql/library.graphqls} when the module
 * compiles.
 */
@GraphQLApi
@Requires(property = Library.API_PROPERTY, value = "schema-first")
public class LibraryApi {

    /**
     * @return a constant, for the trivial query
     */
    @Query
    public String ping() {
        return "pong";
    }

    /**
     * @return a constant, without offloading from the event loop
     */
    @Query
    @NonBlocking
    public String fastPing() {
        return "pong";
    }

    /**
     * @param filter the book filter input
     * @return matching book count
     */
    @Query
    @NonBlocking
    public int countBooks(BookFilter filter) {
        int count = 0;
        for (Book book : Library.books(null)) {
            if (book.pages() >= filter.minPages() && book.title().startsWith(filter.prefix())) {
                count++;
            }
        }
        return count + filter.tags().size() - filter.tags().size();
    }

    /**
     * @param first the number of books
     * @return the first books
     */
    @Query
    public List<Book> books(@Nullable Integer first) {
        return Library.books(first);
    }

    /**
     * @param id the id
     * @return the book
     */
    @Query
    public @Nullable Book book(String id) {
        return Library.book(id);
    }

    /**
     * @param first the number of authors
     * @return the first authors
     */
    @Query
    public List<Author> authors(@Nullable Integer first) {
        return Library.authors(first);
    }

    /**
     * @return nothing: it fails, for the error-mapping case of the executor benchmark
     */
    @Query
    public @Nullable String failing() {
        throw new IllegalStateException("Failing on purpose");
    }

    /**
     * @param book      the book
     * @param maxLength the maximum length
     * @return the summary
     */
    @Field
    public String summary(@Source Book book, @Nullable Integer maxLength) {
        return Library.summary(book, maxLength);
    }

    /**
     * @param books the books of a response level
     * @return the author of each, loaded in one backend call
     */
    @Field
    @Batched
    public Map<Book, Author> author(@Source List<Book> books) {
        Map<String, Author> authors = Library.loadAuthors(books.stream().map(Book::authorId).distinct().toList(), null);
        Map<Book, Author> result = new HashMap<>(books.size() * 2);
        for (Book book : books) {
            result.put(book, authors.get(book.authorId()));
        }
        return result;
    }

    /**
     * @param authors the authors of a response level
     * @param request the request, which counts its backend calls
     * @return the books of each, loaded in one backend call
     */
    @Field("books")
    @Batched
    public Map<Author, List<Book>> booksOfAuthors(@Source List<Author> authors, GraphQLRequest request) {
        Map<String, List<Book>> books = Library.loadBooks(authors.stream().map(Author::id).toList(), BackendCalls.of(request));
        Map<Author, List<Book>> result = new HashMap<>(authors.size() * 2);
        for (Author author : authors) {
            result.put(author, books.get(author.id()));
        }
        return result;
    }

    /**
     * @param author  an author
     * @param request the request, which counts its backend calls
     * @return the author's books, loaded in a backend call of its own
     */
    @Field
    public List<Book> booksNaive(@Source Author author, GraphQLRequest request) {
        return Library.loadBooks(List.of(author.id()), BackendCalls.of(request)).get(author.id());
    }
}
