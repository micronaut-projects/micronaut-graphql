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
package io.micronaut.graphql.docs;

// tag::imports[]
import io.micronaut.graphql.client.GraphQLClientException;
import io.micronaut.graphql.client.GraphQLResponse;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
// end::imports[]

// tag::clazz[]
@MicronautTest
class LibraryClientTest {

    @Inject
    LibraryClient client; // <1>

    @Test
    void books() {
        assertEquals(new Book("1", "Excession", 451), client.books().get(0));
        assertEquals("Ancillary Justice", client.book("2").title());
        assertNull(client.book("42"));
    }
// end::clazz[]

    @Inject
    BranchLibraryClient branchClient;

    @Inject
    BranchFilter branchFilter;

    @Test
    void filterOfOneClient() {
        int before = branchFilter.requests.get();
        client.books();
        branchClient.books();
        assertEquals(before + 1, branchFilter.requests.get());
    }

    @Inject
    OperationFilter operationFilter;

    @Test
    void filterReadsTheOperation() {
        operationFilter.operations.clear();
        branchClient.books();
        assertEquals(List.of("query anonymous"), operationFilter.operations);
    }

    @Test
    void bookById() {
        assertEquals("Excession", client.bookById("1").title());
        assertEquals("Excession", client.title("1"));
    }

    @Test
    void addBook() {
        Book book = client.addBook(new BookInput("Leviathan Wakes", 592));
        assertEquals("Leviathan Wakes", client.book(book.id()).title());
    }

    @Test
    void asynchronous() throws Exception {
        assertEquals("Excession", client.booksAsync().get().get(0).title());
    }

    @Test
    void errors() {
        // tag::errors[]
        GraphQLResponse<List<Book>> response = client.booksOfClosedLibrary(); // <1>
        assertEquals("closed", response.errors().get(0).pathString());
        assertEquals("Excession", response.data().get(0).title());
        // end::errors[]
    }

    @Test
    void exception() {
        // tag::exception[]
        GraphQLClientException e = assertThrows(GraphQLClientException.class,
                () -> client.booksOfClosedLibraryOrFail()); // <1>
        assertEquals("closed", e.getErrors().get(0).pathString());
        // end::exception[]
    }

    @Test
    void subscription() {
        // tag::subscription[]
        List<Integer> ticks = Flux.from(client.ticks(3))
                .collectList()
                .block(Duration.ofSeconds(10));
        assertEquals(List.of(1, 2, 3), ticks);
        // end::subscription[]
    }
// tag::clazz[]
}
// end::clazz[]
