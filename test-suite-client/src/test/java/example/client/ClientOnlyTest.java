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
package example.client;

import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.graphql.InputValue;
import io.micronaut.graphql.client.GraphQLClientException;
import io.micronaut.graphql.client.GraphQLResponse;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The client in an application without the GraphQL server module, against a stub service.
 */
@MicronautTest
class ClientOnlyTest {

    @Inject
    StoreClient client;

    @Inject
    StoreClient.Sse sseClient;

    @Test
    void theServerModuleIsNotOnTheClasspath() {
        ClassLoader classLoader = getClass().getClassLoader();
        assertFalse(ClassUtils.isPresent("io.micronaut.graphql.GraphQLController", classLoader));
        assertFalse(ClassUtils.isPresent("io.micronaut.graphql.GraphQLResponseBodyReader", classLoader));
        List<String> serverEntries = Arrays.stream(System.getProperty("java.class.path").split(File.pathSeparator))
            .filter(entry -> entry.matches(".*[/\\\\]micronaut-graphql-\\d[^/\\\\]*\\.jar")
                || entry.contains(File.separator + "graphql" + File.separator + "build" + File.separator + "classes")
                || entry.contains(File.separator + "graphql" + File.separator + "build" + File.separator + "libs"))
            .toList();
        assertEquals(List.of(), serverEntries);
        assertTrue(ClassUtils.isPresent("io.micronaut.graphql.client.annotation.GraphQLClient", classLoader));
    }

    @Test
    void aQueryReadsAGraphQLResponse() {
        assertEquals(new Book("1", "Excession", List.of("sf")), client.book("1"));
        assertNull(client.book("42"));
    }

    @Test
    void theTypeNameThatAUnionIsReadByIsAddedToTheDocument() {
        assertEquals(List.of(new Item.BookItem("Excession"), new Item.FilmItem(90)), client.items());
    }

    @Test
    void aMutationSendsAnInputObject() {
        assertEquals(new Book("3", "Matter", List.of("culture")), client.addBook(new BookInput("Matter", List.of("culture"), null)));
    }

    @Test
    void anOmittedInputFieldIsLeftOut() {
        assertEquals("{}", client.updateBook("1", new StoreClient.BookPatch(InputValue.omitted(), InputValue.omitted())));
        assertEquals("{\"title\":\"Matter\"}", client.updateBook("1", new StoreClient.BookPatch(InputValue.of("Matter"), InputValue.omitted())));
    }

    @Test
    void errorsAreRead() {
        GraphQLClientException failed = assertThrows(GraphQLClientException.class, client::fail);
        assertEquals("Boom", failed.getErrors().get(0).message());

        GraphQLClientException notExecuted = assertThrows(GraphQLClientException.class, () -> client.book("bad"));
        assertEquals("The id is not valid", notExecuted.getErrors().get(0).message());
        GraphQLResponse<Book> response = client.bookResponse("bad");
        assertNull(response.data());
        assertEquals("The id is not valid", response.errors().get(0).message());
    }

    @Test
    void aSubscriptionRunsOverServerSentEvents() {
        assertEquals(List.of(1, 2, 3), sseClient.ticks(3).collectList().block(Duration.ofSeconds(10)));
    }

    @Test
    void aSubscriptionRunsOverAWebSocket() {
        assertEquals(List.of(1, 2, 3), client.ticks(3).collectList().block(Duration.ofSeconds(10)));
    }
}
