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

import graphql.GraphQLContext;
import io.micronaut.context.annotation.Property;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.graphql.security.GraphQLRolesResolver;
import io.micronaut.graphql.ws.GraphQLWsConnectionInterceptor;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.json.JsonMapper;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.websocket.WebSocketClient;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jspecify.annotations.Nullable;
import reactor.core.publisher.Mono;

import java.security.Principal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * With an interceptor that authenticates a graphql-ws connection by the token in the payload of
 * its {@code connection_init} message, and the roles resolver of Micronaut Security.
 */
@MicronautTest
@Property(name = "example.token-user", value = "true")
class TokenUserTest {

    private static final String USER = "{ whoami maybe optional principal }";

    @Inject
    EmbeddedServer server;

    @Inject
    @Client("/")
    HttpClient client;

    @Inject
    JsonMapper json;

    @Inject
    GraphQLRolesResolver rolesResolver;

    private WebSocketClient webSocketClient;

    @BeforeEach
    void open() {
        webSocketClient = server.getApplicationContext().createBean(WebSocketClient.class, server.getURI());
    }

    @AfterEach
    void close() {
        webSocketClient.close();
    }

    @Test
    void theOperationsOfAConnectionHaveTheRolesOfTheUserThatAnInterceptorAuthenticated() throws Exception {
        try (GraphQLWsTestClient root = connect(null, "token-root"); GraphQLWsTestClient alice = connect(null, "token-alice")) {
            assertEquals(Map.of("accounts", 42), data(execute(root, "{ accounts }")));
            assertTrue(execute(root, "{ __schema { queryType { name } } }").contains("\"Query\""));

            assertTrue(execute(alice, "{ accounts }").contains("FORBIDDEN"));
            assertTrue(execute(alice, "{ __schema { queryType { name } } }").contains("IntrospectionDisabled"));
        }
    }

    @Test
    void aParameterTakesTheUserThatAnInterceptorAuthenticated() throws Exception {
        try (GraphQLWsTestClient root = connect(null, "token-root")) {
            assertEquals(user("root"), data(execute(root, USER)));
        }
    }

    @Test
    void eachConnectionHasItsOwnUser() throws Exception {
        try (GraphQLWsTestClient root = connect(null, "token-root"); GraphQLWsTestClient alice = connect(null, "token-alice");
             GraphQLWsTestClient anonymous = connect(null, null)) {
            assertEquals(user("alice"), data(execute(alice, USER)));
            assertEquals(user("root"), data(execute(root, USER)));
            assertEquals(Map.of("maybe", "anonymous"), data(execute(anonymous, "{ maybe }")));
            assertTrue(execute(anonymous, "{ whoami accounts }").contains("UNAUTHORIZED"));
        }
    }

    @Test
    void theUserOfTheConnectionTakesThePlaceOfThatOfTheRequestThatOpenedIt() throws Exception {
        try (GraphQLWsTestClient alice = connect("root", "token-alice")) {
            assertEquals(user("alice"), data(execute(alice, USER)));
            assertTrue(execute(alice, "{ accounts }").contains("FORBIDDEN"));
        }
        // without a token, the user is that of the request
        try (GraphQLWsTestClient root = connect("root", null)) {
            assertEquals(user("root"), data(execute(root, USER)));
            assertEquals(Map.of("accounts", 42), data(execute(root, "{ accounts }")));
        }
    }

    @Test
    void anHttpRequestKeepsItsOwnUser() {
        Map<?, ?> response = client.toBlocking().retrieve(
                HttpRequest.POST("/graphql", Map.of("query", "{ whoami accounts }")).basicAuth("root", "secret"), Map.class);

        assertEquals(Map.of("whoami", "root", "accounts", 42), response.get("data"));
    }

    @Test
    void aUserThatIsNoAuthenticationHasNoRoles() {
        MutableHttpRequest<?> upgrade = HttpRequest.GET("/graphql-ws");
        upgrade.setUserPrincipal(Authentication.build("root", List.of("ADMIN")));
        GraphQLRequest request = GraphQLRequest.builder("{ accounts }").httpRequest(upgrade).build();

        assertEquals(List.of("ADMIN"), List.copyOf(rolesResolver.roles(request, GraphQLContext.getDefault())));
        // authenticated, but not with the roles of the user of the request
        assertEquals(List.of(), List.copyOf(rolesResolver.roles(request, connectionOf((Principal) () -> "alice"))));
        // not a user at all
        assertNull(rolesResolver.roles(request, connectionOf("alice")));
    }

    private static GraphQLContext connectionOf(Object user) {
        return GraphQLContext.of(Map.of(GraphQLWsConnectionInterceptor.PRINCIPAL_CONTEXT_KEY, user));
    }

    private static Map<String, Object> user(String name) {
        return Map.of("whoami", name, "maybe", name, "optional", name, "principal", name);
    }

    /**
     * Opens a graphql-ws connection.
     *
     * @param user  the user of the request that opens it, if any
     * @param token the token in the payload of the connection_init message, if any
     */
    private GraphQLWsTestClient connect(@Nullable String user, @Nullable String token) throws Exception {
        MutableHttpRequest<?> upgrade = HttpRequest.GET("/graphql-ws");
        if (user != null) {
            upgrade.basicAuth(user, "secret");
        }
        GraphQLWsTestClient ws = Mono.from(webSocketClient.connect(GraphQLWsTestClient.class, upgrade)).block();
        ws.send(json.writeValueAsString(Map.of("type", "connection_init", "payload", token == null ? Map.of() : Map.of("token", token))));
        assertTrue(ws.next().contains("connection_ack"));
        return ws;
    }

    /**
     * Executes an operation.
     *
     * @return the message that answers it
     */
    private String execute(GraphQLWsTestClient ws, String query) throws Exception {
        ws.send(json.writeValueAsString(Map.of("id", "1", "type", "subscribe", "payload", Map.of("query", query))));
        String message = ws.next();
        if (message.contains("\"next\"")) {
            assertTrue(ws.next().contains("complete"));
        }
        return message;
    }

    private Map<?, ?> data(String message) throws Exception {
        Map<?, ?> next = json.readValue(message, Map.class);
        assertEquals("next", next.get("type"), message);
        return (Map<?, ?>) ((Map<?, ?>) next.get("payload")).get("data");
    }
}
