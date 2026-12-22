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

import io.micronaut.json.JsonMapper;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.websocket.WebSocketClient;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
class TokenRolesResolverTest {

    @Inject
    EmbeddedServer server;

    @Inject
    JsonMapper json;

    @Test
    void aGraphQLWsConnectionHasTheRolesOfTheTokenOfItsConnectionInitMessage() throws Exception {
        assertTrue(operation("token-root", "{ accounts }").contains("\"accounts\":42"));
        assertTrue(operation("token-alice", "{ accounts }").contains("FORBIDDEN"));
        assertTrue(operation("token-unknown", "{ accounts }").contains("UNAUTHORIZED"));
    }

    /**
     * @return the first message the server answers an operation with, on a new graphql-ws connection
     */
    private String operation(String token, String query) throws Exception {
        try (WebSocketClient client = server.getApplicationContext().createBean(WebSocketClient.class, server.getURI());
             GraphQLWsTestClient ws = Mono.from(client.connect(GraphQLWsTestClient.class, "/graphql-ws")).block()) {
            ws.send(json.writeValueAsString(Map.of("type", "connection_init", "payload", Map.of("token", token))));
            assertTrue(ws.next().contains("connection_ack"));
            ws.send(json.writeValueAsString(Map.of("id", "1", "type", "subscribe", "payload", Map.of("query", query))));
            return ws.next();
        }
    }
}
