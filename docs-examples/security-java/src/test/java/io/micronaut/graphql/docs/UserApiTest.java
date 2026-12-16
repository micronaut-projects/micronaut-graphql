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

import io.micronaut.graphql.test.GraphQLTester;
import io.micronaut.http.HttpRequest;
import io.micronaut.core.type.Argument;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.json.JsonMapper;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.websocket.WebSocketClient;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
class UserApiTest {

    @Inject
    @Client("/")
    HttpClient client;

    @Inject
    EmbeddedServer server;

    @Inject
    JsonMapper json;

    @Inject
    GraphQLTester tester;

    @Test
    void aResolverTakesTheUserOfTheRequest() {
        String root = query("root", "{ account { owner balance } }");
        assertTrue(root.contains("\"owner\":\"root\"") && root.contains("\"balance\":100"), root);
        assertTrue(query(null, "{ account { owner } }").contains("UNAUTHORIZED"));
        assertTrue(query(null, "{ greeting }").contains("\"greeting\":\"Hello\""));
        assertTrue(query("alice", "{ greeting }").contains("\"greeting\":\"Hello alice\""));
    }

    @Test
    void onlyAnAdministratorMayReadTheBalanceOfAnAccount() {
        String alice = query("alice", "{ account { owner balance } }");
        assertTrue(alice.contains("\"owner\":\"alice\"") && alice.contains("\"balance\":null") && alice.contains("FORBIDDEN"), alice);
    }

    @Test
    void theUserOfAGraphQLWsConnectionIsThatOfItsToken() throws Exception {
        assertTrue(query("alice", "{ me }").contains("\"me\":\"alice\""));
        assertTrue(query(null, "{ me }").contains("\"me\":null"));
        assertTrue(operation("token-alice", "{ me }").contains("\"me\":\"alice\""));
        assertNoUser(operation("token-unknown", "{ me }"));
        assertNoUser(operation(42, "{ me }"));
    }

    @Test
    void theTesterRunsRequestsAsAUser() {
        // tag::users[]
        tester.document("{ accounts }") // <1>
            .execute()
            .errors()
            .expect(error -> "UNAUTHORIZED".equals(error.classification()));

        tester.withUser("root", "ADMIN") // <2>
            .document("{ accounts }")
            .execute()
            .path("accounts").entity(Integer.class).isEqualTo(42);

        tester.withUser(Authentication.build("alice", List.of("USER"))) // <3>
            .document("{ whoami }")
            .execute()
            .path("whoami").entity(String.class).isEqualTo("alice");
        // end::users[]
    }

    private String query(String user, String document) {
        var request = HttpRequest.POST("/graphql", Map.of("query", document));
        if (user != null) {
            request.basicAuth(user, "secret");
        }
        return client.toBlocking().retrieve(request);
    }

    /**
     * Asserts that a message has no user for {@code me}, and no errors, as a failed resolver would
     * also give {@code null}.
     */
    @SuppressWarnings("unchecked")
    private void assertNoUser(String message) throws Exception {
        Map<String, Object> next = json.readValue(message, Argument.mapOf(String.class, Object.class));
        Map<String, Object> payload = (Map<String, Object>) next.get("payload");
        Map<String, Object> data = (Map<String, Object>) payload.get("data");
        assertTrue(data.containsKey("me"), message);
        assertNull(data.get("me"), message);
        assertFalse(payload.containsKey("errors"), message);
    }

    /**
     * @return the first message the server answers an operation with, on a new graphql-ws connection
     */
    private String operation(Object token, String query) throws Exception {
        try (WebSocketClient webSocketClient = server.getApplicationContext().createBean(WebSocketClient.class, server.getURI());
             GraphQLWsTestClient ws = Mono.from(webSocketClient.connect(GraphQLWsTestClient.class, "/graphql-ws")).block()) {
            ws.send(json.writeValueAsString(Map.of("type", "connection_init", "payload", Map.of("token", token))));
            assertTrue(ws.next().contains("connection_ack"));
            ws.send(json.writeValueAsString(Map.of("id", "1", "type", "subscribe", "payload", Map.of("query", query))));
            return ws.next();
        }
    }
}
