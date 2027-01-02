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

import io.micronaut.context.annotation.Property;
import io.micronaut.graphql.test.GraphQLTester;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.json.JsonMapper;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
@Property(name = "graphql.execution.incremental.enabled", value = "true")
class DeferTest {

    static final String QUERY = "{ book(id: \"1\") { title ... @defer(label: \"author\") { author { name } } } }";

    @Inject
    GraphQLTester tester;

    static final String DELIMITER = "\r\n---\r\n";
    static final String CLOSE_DELIMITER = "\r\n-----\r\n";
    static final String PART_HEADERS = "Content-Type: application/json; charset=utf-8\r\n\r\n";

    @Inject
    @Client("/")
    HttpClient client;

    @Inject
    JsonMapper jsonMapper;

    @Test
    void deferredAuthor() {
        // tag::defer[]
        List<GraphQLTester.Response> responses = tester
            .document("{ book(id: \"1\") { title ... @defer(label: \"author\") { author { name } } } }")
            .executeIncremental() // <1>
            .take(2);
        responses.get(0).path("book.title").entity(String.class).isEqualTo("Excession"); // <2>
        Map<String, Object> payload = responses.get(1).toMap(); // <3>
        // end::defer[]
        assertEquals(Map.of(
            "incremental", List.of(Map.of(
                "path", List.of("book"),
                "label", "author",
                "data", Map.of("author", Map.of("name", "Iain M. Banks")))),
            "hasNext", false), payload);
    }

    @Test
    void multipartResponse() {
        HttpResponse<byte[]> response = client.toBlocking().exchange(HttpRequest.POST("/graphql", Map.of("query", QUERY))
            .header(HttpHeaders.ACCEPT, "multipart/mixed;deferSpec=20220824, application/json"), byte[].class);
        String body = new String(response.body(), StandardCharsets.UTF_8);
        assertEquals("multipart/mixed; boundary=\"-\"; deferSpec=20220824", response.header(HttpHeaders.CONTENT_TYPE));
        // the framing: a delimiter line before each part, and the close delimiter line after the last
        assertTrue(body.startsWith(DELIMITER), body);
        assertTrue(body.endsWith(CLOSE_DELIMITER), body);
        String[] parts = body.substring(DELIMITER.length(), body.length() - CLOSE_DELIMITER.length()).split(DELIMITER);
        assertEquals(2, parts.length, body);
        for (String part : parts) {
            assertTrue(part.startsWith(PART_HEADERS), part);
        }
        // the JSON of each part, as objects
        assertEquals(Map.of(
            "data", Map.of("book", Map.of("title", "Excession")),
            "hasNext", true), json(parts[0]));
        assertEquals(Map.of(
            "incremental", List.of(Map.of(
                "path", List.of("book"),
                "label", "author",
                "data", Map.of("author", Map.of("name", "Iain M. Banks")))),
            "hasNext", false), json(parts[1]));
    }

    private Map<?, ?> json(String part) {
        try {
            return jsonMapper.readValue(part.substring(PART_HEADERS.length()), Map.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void refusedWithoutMultipart() {
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () ->
            client.toBlocking().exchange(HttpRequest.POST("/graphql", Map.of("query", QUERY))
                .header(HttpHeaders.ACCEPT, "application/json"), String.class));
        assertEquals(406, e.code());
    }
}
