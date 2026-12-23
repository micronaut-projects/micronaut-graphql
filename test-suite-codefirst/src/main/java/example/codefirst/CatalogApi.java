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
package example.codefirst;

import io.micronaut.core.annotation.NonNull;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.graphql.annotation.Field;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.GraphQLDescription;
import io.micronaut.graphql.annotation.GraphQLDirectiveDefinition;
import io.micronaut.graphql.annotation.GraphQLId;
import io.micronaut.graphql.annotation.Mutation;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.graphql.annotation.Source;
import io.micronaut.graphql.annotation.Subscription;
import io.micronaut.graphql.InputValue;
import io.micronaut.graphql.pagination.Connection;
import io.micronaut.graphql.pagination.DataConnections;
import io.micronaut.graphql.pagination.PageInfo;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * A code-first API: the schema is generated from these methods and the types they reach.
 */
@GraphQLApi
@GraphQLDirectiveDefinition("directive @key(fields: String!) repeatable on OBJECT | INTERFACE")
public class CatalogApi {

    private final AtomicInteger pageInfoResolved = new AtomicInteger();

    private final List<Book> books = new CopyOnWriteArrayList<>(List.of(
            new Book("1", "Dune", Genre.SCIFI, LocalDate.of(1965, 8, 1), 20_000_000_000L, List.of("classic", "desert")),
            new Book("2", "SPQR", Genre.HISTORY, LocalDate.of(2015, 10, 20), 1_000_000L, List.of("rome")),
            new Book("3", "Middlemarch", Genre.FICTION, LocalDate.of(1871, 12, 1), 5_000_000L, List.of()),
            new Book("4", "Hyperion", Genre.SCIFI, LocalDate.of(1989, 5, 26), 2_000_000L, List.of("pilgrimage"))));

    @Query
    @GraphQLDescription("Lists the books, of one genre if given")
    public @NonNull List<@NonNull Book> books(@Nullable Genre genre) {
        return books.stream().filter(book -> genre == null || book.genre() == genre).toList();
    }

    @Query
    public Optional<Book> book(@GraphQLId @NonNull String id) {
        return books.stream().filter(book -> book.id().equals(id)).findFirst();
    }

    @Query
    public @NonNull Connection<Book> bookPage(@Nullable Integer first, @Nullable String after) {
        Pageable pageable = DataConnections.pageable(first, after);
        int from = (int) Math.min(pageable.getOffset(), books.size());
        int to = Math.min(from + pageable.getSize(), books.size());
        return DataConnections.of(Page.of(books.subList(from, to), pageable, (long) books.size()));
    }

    @Query
    public @NonNull List<@NonNull Media> search(@NonNull String text) {
        List<Media> results = new ArrayList<>();
        books.stream().filter(book -> book.title().contains(text)).forEach(results::add);
        if ("History Hour".contains(text)) {
            results.add(new Podcast("History Hour", 120));
        }
        return results;
    }

    @Query
    public long totalSold() {
        return books.stream().mapToLong(Book::sold).sum();
    }

    @Query
    public @NonNull List<@NonNull Book> publishedSince(@NonNull LocalDate date) {
        return books.stream().filter(book -> !book.published().isBefore(date)).toList();
    }

    @Query
    public @NonNull String describeSearch(@NonNull BookSearch search) {
        return search.title() + "|" + search.limit() + "|" + search.genre() + "|" + search.after();
    }

    /**
     * Declares the lists as kapt writes those of Kotlin, whose elements are wildcards.
     */
    @Query
    @SuppressWarnings("java:S1452") // the wildcards are what the test is about
    public @NonNull CompletionStage<? extends @NonNull List<? extends @NonNull Book>> filtered(
            @NonNull List<? extends @NonNull BookFilter> filters, @NonNull Optional<? extends Genre> except) {
        return CompletableFuture.completedFuture(books.stream()
                .filter(book -> filters.stream().anyMatch(filter -> filter.accepts(book)))
                .filter(book -> except.isEmpty() || book.genre() != except.get()).toList());
    }

    @Mutation
    public @NonNull Book addBook(@NonNull BookInput input) {
        if (input.importedBy() != null || !input.source().isOmitted()) {
            throw new IllegalStateException("An ignored component is never set from the request");
        }
        Book book = new Book(String.valueOf(books.size() + 1), input.title(), input.genre(), input.published(), 0, List.of());
        books.add(book);
        return book;
    }

    @Subscription
    public Publisher<@NonNull Book> bookFeed(int count) {
        return Flux.fromIterable(books).take(count);
    }

    @Query
    public @NonNull Coordinates midpoint(@NonNull Coordinates from, @NonNull Coordinates to) {
        return new Coordinates((from.latitude() + to.latitude()) / 2, (from.longitude() + to.longitude()) / 2);
    }

    @Query
    public @NonNull String spanLength(@NonNull Span span) {
        return span.length() + " " + span.unit();
    }

    @Query
    public @NonNull Span longest(@NonNull List<@NonNull Span> spans) {
        return spans.stream().max(Comparator.comparingDouble(Span::length)).orElseThrow();
    }

    @Query
    public Shelf.Mark nextMark(Shelf.Mark mark) {
        return new Shelf.Mark(mark.aisle(), mark.number() + 1);
    }

    @Query
    public @NonNull String ratings(@NonNull List<InputValue<Integer>> values) {
        return values.stream().map(value -> value.isNull() ? "none" : String.valueOf(value.get())).collect(Collectors.joining(","));
    }

    @Query
    @SuppressWarnings({"unchecked", "rawtypes"})
    public @NonNull Optional<String> @NonNull [] firstTags() {
        return books.stream().map(book -> book.tags().stream().findFirst()).toArray(Optional[]::new);
    }

    @Field(type = "BookConnection", value = "pageInfo")
    public @NonNull PageInfo pageInfo(@Source Connection<Book> connection) {
        pageInfoResolved.incrementAndGet();
        return connection.pageInfo();
    }

    /**
     * @return how many times the pageInfo resolver ran
     */
    public int pageInfoResolved() {
        return pageInfoResolved.get();
    }

    @Field
    public @NonNull String summary(@Source Book book) {
        return book.title() + " (" + book.published().getYear() + ")";
    }
}
