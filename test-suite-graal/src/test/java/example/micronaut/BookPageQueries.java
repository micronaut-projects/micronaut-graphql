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

import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.HttpClient;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

final class BookPageQueries {

    private BookPageQueries() {
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> page(HttpClient client, String field) {
        Map<String, Object> response = client.toBlocking().retrieve(
            HttpRequest.POST("/graphql", Map.of("query",
                "{ page: " + field + " { edges { node { name } cursor } pageInfo { hasNextPage endCursor } } }")),
            Map.class);
        assertNull(response.get("errors"), () -> String.valueOf(response.get("errors")));
        Map<String, Object> data = (Map<String, Object>) response.get("data");
        assertNotNull(data);
        return (Map<String, Object>) data.get("page");
    }

    /**
     * @return the errors of a page that is not given
     */
    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> errors(HttpClient client, String field) {
        Map<String, Object> response = client.toBlocking().retrieve(
            HttpRequest.POST("/graphql", Map.of("query", "{ page: " + field + " { edges { cursor } } }")),
            Map.class);
        Map<String, Object> data = (Map<String, Object>) response.get("data");
        assertNull(data == null ? null : data.get("page"), () -> String.valueOf(response));
        assertNotNull(response.get("errors"));
        return (List<Map<String, Object>>) response.get("errors");
    }

    /**
     * Checks that the cursors and sizes that no page has are refused as requests that are not
     * valid, rather than read.
     */
    static void refusesInvalidArguments(HttpClient client) {
        for (String field : List.of("bookPage(after: \"-2000000000\")", "bookPage(after: \"-1\")", "bookPage(after: \"x\")",
            "bookPage(after: \"99999999999\")", "bookPage(first: -1)")) {
            List<Map<String, Object>> errors = errors(client, field);
            assertEquals(1, errors.size(), () -> field + ": " + errors);
            assertEquals("BAD_REQUEST", ((Map<String, Object>) errors.get(0).get("extensions")).get("classification"),
                () -> field + ": " + errors);
        }
        // a cursor past the last book, even the largest, is the cursor of an empty page
        assertEquals(List.of(), page(client, "bookPage(after: \"2147483647\")").get("edges"));
    }
}
