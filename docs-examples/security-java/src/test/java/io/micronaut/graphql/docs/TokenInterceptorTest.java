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

import graphql.GraphQLContext;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.graphql.ws.GraphQLWsConnectionInterceptor;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.json.JsonMapper;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.websocket.WebSocketClient;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Mono;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
@Property(name = "spec.name", value = "TokenInterceptorTest")
class TokenInterceptorTest {

    @Inject
    EmbeddedServer server;

    @Inject
    JsonMapper json;

    @Inject
    TokenInterceptor interceptor;

    @Test
    void theUserOfTheOperationsOfAConnectionIsThatOfItsToken() throws Exception {
        assertTrue(operation("token-alice", "{ me }").contains("\"me\":\"alice\""));
        assertTrue(operation("token-root", "{ me accounts }").contains("\"accounts\":42"));
    }

    @Test
    void aConnectionWithAnUnknownTokenIsRejected() {
        GraphQLContext context = GraphQLContext.newContext().build();
        // the session is null: the interceptor keeps nothing in it
        Mono<Map<String, Object>> ack = Mono.from(interceptor.onConnectionInit(Map.of("token", "nope"), null, context));
        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(HttpStatusException.class, ack::block).getStatus());
        assertFalse(context.hasKey(GraphQLWsConnectionInterceptor.PRINCIPAL_CONTEXT_KEY));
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

/**
 * Validates the tokens of the example.
 */
@Singleton
@Requires(property = "spec.name", value = "TokenInterceptorTest")
class KnownTokens implements TokenValidator {

    private final Tokens tokens;

    KnownTokens(Tokens tokens) {
        this.tokens = tokens;
    }

    @Override
    public Publisher<Authentication> validate(String token) {
        return Mono.justOrEmpty(tokens.user(token)).map(user -> Authentication.build(user, tokens.roles(token)));
    }
}
