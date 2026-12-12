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

import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
class AccountApiTest {

    @Inject
    @Client("/")
    HttpClient client;

    @Test
    void anyoneMayQueryHello() {
        assertTrue(query(null, "{ hello }").contains("\"hello\":\"world\""));
    }

    @Test
    void onlyAnAdministratorMayQueryAccounts() {
        assertTrue(query(null, "{ accounts }").contains("UNAUTHORIZED"));
        assertTrue(query("alice", "{ accounts }").contains("FORBIDDEN"));
        assertTrue(query("root", "{ accounts }").contains("\"accounts\":42"));
    }

    private String query(String user, String document) {
        var request = HttpRequest.POST("/graphql", Map.of("query", document));
        if (user != null) {
            request.basicAuth(user, "secret");
        }
        return client.toBlocking().retrieve(request);
    }
}
