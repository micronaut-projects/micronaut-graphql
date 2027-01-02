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
package io.micronaut.graphql.client.it;

import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.Mutation;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.graphql.annotation.Subscription;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The test service.
 */
@GraphQLApi
public class LibraryApi {

    private final SubscriptionRecorder recorder;

    private final Map<String, StoredBook> books = new ConcurrentHashMap<>(Map.of(
        "1", new StoredBook("1", "Excession", 451, Genre.FICTION, new Author("Iain M. Banks")),
        "2", new StoredBook("2", "SPQR", 608, Genre.HISTORY, new Author("Mary Beard"))));

    LibraryApi(SubscriptionRecorder recorder) {
        this.recorder = recorder;
    }

    @Query
    public List<StoredBook> books() {
        return books.values().stream().sorted(Comparator.comparing(StoredBook::id)).toList();
    }

    @Query
    public @Nullable StoredBook book(String id) {
        return books.get(id);
    }

    @Query
    public List<StoredBook> search(@Nullable String title, @Nullable Genre genre) {
        return books().stream()
            .filter(book -> title == null || book.title().contains(title))
            .filter(book -> genre == null || book.genre() == genre)
            .toList();
    }

    @Query
    public @Nullable String fail() {
        throw new IllegalStateException("The library is closed");
    }

    @Mutation
    public StoredBook addBook(BookInput input) {
        StoredBook book = new StoredBook(String.valueOf(books.size() + 1), input.title(), input.pages(), input.genre(),
            new Author("Anonymous"));
        books.put(book.id(), book);
        return book;
    }

    @Subscription
    public Publisher<Integer> ticks(int count) {
        return Flux.interval(Duration.ofMillis(20))
            .onBackpressureBuffer()
            .map(tick -> tick.intValue() + 1)
            .take(count)
            .doFinally(recorder::record);
    }

    @Subscription
    public Publisher<Integer> burst(int count) {
        // the subscription stays open, so that a subscriber that closes the connection cancels it
        return Flux.range(1, count).concatWith(Flux.never()).doFinally(recorder::record);
    }

    @Subscription
    public Publisher<Integer> failing() {
        return Flux.concat(Flux.just(1), Flux.error(new IllegalStateException("The ticks stopped")));
    }
}
