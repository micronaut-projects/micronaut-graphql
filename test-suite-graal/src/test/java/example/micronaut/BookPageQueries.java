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

import java.util.Map;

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
}
