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
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
@Property(name = "spec.name", value = "DatabaseDocumentStoreTest")
@Property(name = "graphql.persisted-documents.enabled", value = "true")
class DatabaseDocumentStoreTest {

    @Inject
    @Client("/")
    HttpClient client;

    @Test
    void aDocumentIsFoundInTheStore() {
        String response = client.toBlocking().retrieve(HttpRequest.POST("/graphql", Map.of("documentId", "first-book")));
        assertTrue(response.contains("Excession"), response);
    }

    @Singleton
    @Requires(property = "spec.name", value = "DatabaseDocumentStoreTest")
    static class InMemoryDocuments implements DocumentRepository {

        private final Map<String, String> documents = Map.of("first-book", "{ books(first: 1) { title } }");

        @Override
        public Optional<String> findBody(String id) {
            return Optional.ofNullable(documents.get(id));
        }
    }
}
