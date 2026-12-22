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
package example.security;

import io.micronaut.context.annotation.Property;
import io.micronaut.json.JsonMapper;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.websocket.WebSocketClient;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * With a roles resolver of the application, which reads a token from the payload of the
 * {@code connection_init} message.
 */
@MicronautTest
@Property(name = "example.token-roles", value = "true")
class TokenRolesTest {

    @Inject
    EmbeddedServer server;

    @Inject
    JsonMapper json;

    @Inject
    AlertApi alerts;

    @Test
    void aGraphQLWsConnectionGetsTheRolesOfTheTokenOfItsConnectionInitMessage() throws Exception {
        assertEquals("{\"accounts\":42}", operation("token-root", "{ accounts }"));
        assertTrue(operation("token-root", "{ __schema { queryType { name } } }").contains("\"Query\""));

        assertTrue(operation("token-alice", "{ accounts }").contains("FORBIDDEN"));
        assertTrue(operation("token-alice", "{ __schema { queryType { name } } }").contains("IntrospectionDisabled"));
        assertTrue(operation(null, "{ accounts }").contains("UNAUTHORIZED"));
    }

    @Test
    void aRoleRevokedWhileASubscriptionRunsEndsItAtTheNextEvent() throws Exception {
        try (WebSocketClient webSocketClient = server.getApplicationContext().createBean(WebSocketClient.class, server.getURI());
             GraphQLWsTestClient ws = Mono.from(webSocketClient.connect(GraphQLWsTestClient.class, "/graphql-ws")).block()) {
            ws.send(json.writeValueAsString(Map.of("type", "connection_init", "payload", Map.of("token", "token-root"))));
            assertTrue(ws.next().contains("connection_ack"));
            ws.send(json.writeValueAsString(Map.of("id", "1", "type", "subscribe", "payload", Map.of("query", "subscription { alerts }"))));
            awaitSubscribers(1);

            alerts.send(1);
            assertEquals(Map.of("alerts", 1), payload(ws.next()).get("data"));

            Users.grant("root", List.of("USER"));
            alerts.send(2);
            Map<?, ?> denied = payload(ws.next());
            assertTrue(denied.get("errors").toString().contains("FORBIDDEN"), denied::toString);
            assertTrue(denied.get("data") == null || ((Map<?, ?>) denied.get("data")).get("alerts") == null, denied::toString);
            Map<?, ?> complete = json.readValue(ws.next(), Map.class);
            assertEquals("complete", complete.get("type"));
            awaitSubscribers(0);
        } finally {
            Users.grant("root", List.of("ADMIN"));
        }
    }

    private Map<?, ?> payload(String message) throws Exception {
        Map<?, ?> next = json.readValue(message, Map.class);
        assertEquals("next", next.get("type"), message);
        return (Map<?, ?>) next.get("payload");
    }

    private void awaitSubscribers(int count) throws InterruptedException {
        for (int i = 0; i < 100 && alerts.subscribers() != count; i++) {
            Thread.sleep(50);
        }
        assertEquals(count, alerts.subscribers());
    }

    /**
     * Executes an operation on a new graphql-ws connection.
     *
     * @return the data of the operation's result, or the message the server answered with
     */
    private String operation(String token, String query) throws Exception {
        try (WebSocketClient webSocketClient = server.getApplicationContext().createBean(WebSocketClient.class, server.getURI());
             GraphQLWsTestClient ws = Mono.from(webSocketClient.connect(GraphQLWsTestClient.class, "/graphql-ws")).block()) {
            ws.send(json.writeValueAsString(Map.of("type", "connection_init", "payload", token == null ? Map.of() : Map.of("token", token))));
            assertTrue(ws.next().contains("connection_ack"));
            ws.send(json.writeValueAsString(Map.of("id", "1", "type", "subscribe", "payload", Map.of("query", query))));
            String message = ws.next();
            Map<?, ?> next = json.readValue(message, Map.class);
            if ("next".equals(next.get("type")) && next.get("payload") instanceof Map<?, ?> payload
                    && payload.get("data") instanceof Map<?, ?> data && !payload.containsKey("errors")) {
                return json.writeValueAsString(data);
            }
            return message;
        }
    }

}
