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
package example.micronaut;

import example.micronaut.BookClient.ClientAuthor;
import example.micronaut.BookClient.ClientBook;
import example.micronaut.BookClient.ClientEdge;
import example.micronaut.BookClient.DeferredBook;
import example.micronaut.BookClient.Filter;
import io.micronaut.context.annotation.Property;
import io.micronaut.graphql.client.GraphQLClientException;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Calls the GraphQL API of the application with a {@code @GraphQLClient}, on the JVM and in a native image.
 */
@MicronautTest
@Property(name = "graal.api.mode", value = "codefirst")
@Property(name = "graphql.execution.incremental.enabled", value = "true")
class BookClientTest {

    private static final ClientBook MOBY_DICK = new ClientBook("Moby Dick", 635, new ClientAuthor("Herman", "Melville"));
    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    @Inject
    BookClient client;

    @Inject
    BookClient.Sse sseClient;

    @Test
    void aQuerySendsAnInputObjectAndReadsNestedRecords() {
        assertEquals(List.of(MOBY_DICK), client.books(new Filter(List.of("book-1", "book-2"), 600)));
    }

    @Test
    void anEmptyListAndANullAreSentAsTheyAre() {
        // the service refuses a filter without its ids, which Micronaut Serialization leaves out of an object by default
        assertEquals(List.of(), client.books(new Filter(List.of(), null)));
    }

    @Test
    void aMutationReturnsWhatItWasSent() {
        ClientBook book = new ClientBook("Excession", 451, new ClientAuthor("Iain", "Banks"));
        assertEquals(book, client.addBook(book));
    }

    @Test
    void anErrorIsThrownWithItsExtensions() {
        assertEquals(List.of(new ClientEdge("0")), client.page(1));
        GraphQLClientException e = assertThrows(GraphQLClientException.class, () -> client.page(-1));
        assertEquals(1, e.getErrors().size());
        assertEquals("first must not be negative", e.getErrors().get(0).message());
        assertEquals(List.of("bookPage"), e.getErrors().get(0).path());
        assertEquals("BAD_REQUEST", e.getErrors().get(0).extensions().get("classification"));
    }

    @Test
    void aDeferredFragmentArrivesAfterTheRestOfTheQuery() {
        assertEquals(List.of(new DeferredBook("Moby Dick", null, null), new DeferredBook("Moby Dick", 635, new ClientAuthor("Herman", "Melville"))),
            client.deferredBook("book-2").collectList().block(TIMEOUT));
    }

    @Test
    void aSubscriptionRunsOverAWebSocket() {
        assertArrivals(client.arrivals(2));
    }

    @Test
    void aSubscriptionRunsOverServerSentEvents() {
        assertArrivals(sseClient.arrivals(2));
    }

    @Test
    void aBlockingCallOnAnEventLoopThreadIsRefused() {
        Flux<List<ClientEdge>> blocking = sseClient.arrivals(1).map(book -> client.page(1));
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> blocking.blockLast(TIMEOUT));
        assertTrue(e.getMessage().startsWith("Cannot execute synchronous blocking GraphQL client operation"), e::getMessage);
    }

    private static void assertArrivals(Flux<ClientBook> arrivals) {
        List<ClientBook> books = arrivals.collectList().block(TIMEOUT);
        assertEquals(2, books.size());
        assertEquals("Harry Potter and the Philosopher's Stone", books.get(0).name());
        assertEquals(MOBY_DICK, books.get(1));
    }
}
