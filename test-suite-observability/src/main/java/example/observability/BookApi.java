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
package example.observability;

import io.micronaut.graphql.annotation.Field;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.graphql.annotation.Source;

import io.opentelemetry.api.baggage.Baggage;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@GraphQLApi
public class BookApi {

    /**
     * The number of times the hanging field was resolved.
     */
    public static final AtomicInteger HANGING_CALLS = new AtomicInteger();

    private static final Map<String, Author> AUTHORS = Map.of("a1", new Author("a1", "Ursula"), "a2", new Author("a2", "Iain"));

    @Query
    public List<Book> books() {
        return List.of(new Book("1", "The Dispossessed", "a1"), new Book("2", "Excession", "a2"));
    }

    @Query
    public String failing() {
        throw new IllegalStateException("broken");
    }

    @Query
    public CompletionStage<List<Book>> asyncBooks() {
        // completes on another thread, which resolves the fields of the books
        return CompletableFuture.supplyAsync(this::books, CompletableFuture.delayedExecutor(20, TimeUnit.MILLISECONDS));
    }

    @Query
    public Mono<String> late() {
        // fails after GraphQL Java subscribes, once the data fetcher has returned
        return Mono.delay(Duration.ofMillis(50)).then(Mono.error(new IllegalStateException("late failure")));
    }

    @Query
    public CompletionStage<String> hanging() {
        HANGING_CALLS.incrementAndGet();
        // never completes
        return new CompletableFuture<>();
    }

    @Field
    public String region(@Source Book book) {
        return Baggage.current().getEntryValue("region");
    }

    static Author author(String id) {
        return AUTHORS.get(id);
    }
}
