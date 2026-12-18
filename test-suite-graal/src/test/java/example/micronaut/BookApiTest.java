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

import io.micronaut.context.annotation.Property;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
@Property(name = "graal.api.mode", value = "codefirst")
class BookApiTest {

    @Inject
    @Client("/")
    HttpClient client;

    @Test
    void cursorsAndSizesThatNoPageHasAreRefused() {
        BookPageQueries.refusesInvalidArguments(client);
    }

    @Test
    @SuppressWarnings("unchecked")
    void graphQLApiResolvesIntrospectedRecordsAndConnection() {
        Map<String, Object> response = client.toBlocking().retrieve(
            HttpRequest.POST("/graphql", Map.of("query",
                "{ bookById(id: \"book-1\") { name pageCount author { firstName lastName } } "
                    + "bookPage(first: 2) { edges { node { name } cursor } pageInfo { hasNextPage endCursor } } }")),
            Map.class);
        Map<String, Object> data = (Map<String, Object>) response.get("data");
        assertNotNull(data);
        Map<String, Object> book = (Map<String, Object>) data.get("bookById");
        assertEquals("Harry Potter and the Philosopher's Stone", book.get("name"));
        assertEquals(223, book.get("pageCount"));
        assertEquals(Map.of("firstName", "Joanne", "lastName", "Rowling"), book.get("author"));

        Map<String, Object> page = (Map<String, Object>) data.get("bookPage");
        assertEquals(List.of(
            Map.of("node", Map.of("name", "Harry Potter and the Philosopher's Stone"), "cursor", "0"),
            Map.of("node", Map.of("name", "Moby Dick"), "cursor", "1")), page.get("edges"));
        Map<String, Object> pageInfo = (Map<String, Object>) page.get("pageInfo");
        assertTrue((Boolean) pageInfo.get("hasNextPage"));
        assertEquals("1", pageInfo.get("endCursor"));

        // the rest of the books, after the end cursor, without a number of books
        Map<String, Object> rest = BookPageQueries.page(client, "bookPage(after: \"1\")");
        assertEquals(List.of(Map.of("node", Map.of("name", "Interview with the vampire"), "cursor", "2")), rest.get("edges"));
        assertEquals(Map.of("hasNextPage", false, "endCursor", "2"), rest.get("pageInfo"));
    }
}
