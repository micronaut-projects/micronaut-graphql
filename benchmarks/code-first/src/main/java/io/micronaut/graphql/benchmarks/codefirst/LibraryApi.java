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

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.NonBlocking;
import io.micronaut.core.annotation.NonNull;
import io.micronaut.graphql.annotation.Batched;
import io.micronaut.graphql.annotation.Field;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.GraphQLId;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.graphql.annotation.Source;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The API of the schema-first module, code first: the schema is generated from these methods and
 * the types they reach.
 */
@GraphQLApi
@Requires(property = Library.API_PROPERTY, value = "code-first")
public class LibraryApi {

    /**
     * @return a constant, for the trivial query
     */
    @Query
    public @NonNull String ping() {
        return "pong";
    }

    /**
     * @return a constant, without offloading from the event loop
     */
    @Query
    @NonBlocking
    public @NonNull String fastPing() {
        return "pong";
    }

    /**
     * @param filter the book filter input
     * @return matching book count
     */
    @Query
    @NonBlocking
    public int countBooks(@NonNull BookFilter filter) {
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
    public @NonNull List<@NonNull Book> books(@Nullable Integer first) {
        return Library.books(first);
    }

    /**
     * @param id the id
     * @return the book
     */
    @Query
    public @Nullable Book book(@GraphQLId @NonNull String id) {
        return Library.book(id);
    }

    /**
     * @param first the number of authors
     * @return the first authors
     */
    @Query
    public @NonNull List<@NonNull Author> authors(@Nullable Integer first) {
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
    public @NonNull String summary(@Source Book book, @Nullable Integer maxLength) {
        return Library.summary(book, maxLength);
    }

    /**
     * @param books the books of a response level
     * @return the author of each, loaded in one backend call
     */
    @Field
    @Batched
    public Map<Book, @NonNull Author> author(@Source List<Book> books) {
        Map<String, Author> authors = Library.loadAuthors(books.stream().map(Book::authorId).distinct().toList());
        Map<Book, Author> result = new HashMap<>(books.size() * 2);
        for (Book book : books) {
            result.put(book, authors.get(book.authorId()));
        }
        return result;
    }

    /**
     * @param authors the authors of a response level
     * @return the books of each, loaded in one backend call
     */
    @Field("books")
    @Batched
    public Map<Author, @NonNull List<@NonNull Book>> booksOfAuthors(@Source List<Author> authors) {
        Map<String, List<Book>> books = Library.loadBooks(authors.stream().map(Author::id).toList());
        Map<Author, List<Book>> result = new HashMap<>(authors.size() * 2);
        for (Author author : authors) {
            result.put(author, books.get(author.id()));
        }
        return result;
    }

    /**
     * @param author an author
     * @return the author's books, loaded in a backend call of its own
     */
    @Field
    public @NonNull List<@NonNull Book> booksNaive(@Source Author author) {
        return Library.loadBooks(List.of(author.id())).get(author.id());
    }
}
