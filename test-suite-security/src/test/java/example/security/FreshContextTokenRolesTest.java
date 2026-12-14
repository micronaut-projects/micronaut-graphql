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

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * With a roles resolver of the application, which reads a token from the payload of the
 * {@code connection_init} message, and a customizer that gives each input a context of its own:
 * the resolver still finds the payload.
 */
@MicronautTest
@Property(name = "example.token-roles", value = "true")
@Property(name = "example.fresh-context", value = "true")
class FreshContextTokenRolesTest {

    @Inject
    EmbeddedServer server;

    @Inject
    JsonMapper json;

    @Test
    void theRolesOfTheTokenSurviveACustomizerThatReplacesTheContext() throws Exception {
        assertEquals("{\"accounts\":42}", operation("token-root", "{ accounts }"));
        assertTrue(operation("token-root", "{ __schema { queryType { name } } }").contains("\"Query\""));

        assertTrue(operation("token-alice", "{ accounts }").contains("FORBIDDEN"));
        assertTrue(operation("token-alice", "{ __schema { queryType { name } } }").contains("IntrospectionDisabled"));
        assertTrue(operation(null, "{ accounts }").contains("UNAUTHORIZED"));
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
