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

import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.json.JsonMapper;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.websocket.WebSocketClient;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
class SecurityTest {

    @Inject
    @Client("/")
    HttpClient client;

    @Inject
    EmbeddedServer server;

    @Inject
    JsonMapper json;

    @Test
    void anAnonymousRequestGetsTheFieldsItMayAndAnErrorForEachOther() {
        Map<String, Object> response = execute(null, "{ hello me accounts }");

        assertEquals(Map.of("hello", "world"), withoutNulls(data(response)));
        assertNull(data(response).get("me"));
        assertEquals(Map.of("me", "UNAUTHORIZED", "accounts", "UNAUTHORIZED"), errors(response));
    }

    @Test
    void anAuthenticatedUserWithoutTheRoleIsForbidden() {
        Map<String, Object> response = execute("alice", "{ hello me accounts audit nobody }");

        assertEquals(Map.of("hello", "world", "me", "alice"), withoutNulls(data(response)));
        assertEquals(Map.of("accounts", "FORBIDDEN", "audit", "FORBIDDEN", "nobody", "FORBIDDEN"), errors(response));
    }

    @Test
    void aUserWithTheRoleGetsTheField() {
        Map<String, Object> response = execute("root", "{ me accounts audit nobody }");

        assertEquals(Map.of("me", "root", "accounts", 42, "audit", "clean"), withoutNulls(data(response)));
        assertEquals(Map.of("nobody", "FORBIDDEN"), errors(response));
    }

    @Test
    void anAnnotationOfTheApplicationThatCarriesARuleIsChecked() {
        assertEquals(Map.of("report", "FORBIDDEN"), errors(execute("alice", "{ report }")));
        assertEquals(Map.of("report", "quarterly"), data(execute("root", "{ report }")));
        assertEquals(Map.of("report", "UNAUTHORIZED"), errors(execute(null, "{ report }")));
    }

    @Test
    void aRepeatedValueIsAllowed() {
        assertEquals(Map.of("repeated", "once"), data(execute("alice", "{ repeated }")));
        assertEquals(Map.of("repeatedRole", "FORBIDDEN"), errors(execute("alice", "{ repeatedRole }")));
        assertEquals(Map.of("repeatedRole", "once"), data(execute("root", "{ repeatedRole }")));
    }

    @Test
    void denyAllWinsOverTheOtherValuesOfSecured() {
        assertEquals(Map.of("denied", "UNAUTHORIZED"), errors(execute(null, "{ denied }")));
        assertEquals(Map.of("denied", "FORBIDDEN"), errors(execute("root", "{ denied }")));
    }

    @Test
    void theValuesOfRolesAllowedAreRoleNames() {
        assertEquals(Map.of("literalRole", "UNAUTHORIZED"), errors(execute(null, "{ literalRole }")));
        assertEquals(Map.of("literalRole", "FORBIDDEN"), errors(execute("root", "{ literalRole }")));
    }

    @Test
    void aRoleOfRolesAllowedNamedLikeARuleIsARoleName() {
        assertEquals(Map.of("oddRole", "for a role named denyAll()"), data(execute("odd", "{ oddRole }")));
        assertEquals(Map.of("oddRole", "FORBIDDEN"), errors(execute("root", "{ oddRole }")));
    }

    @Test
    void aMethodAnnotationTakesPrecedenceOverTheBeans() {
        Map<String, Object> response = execute(null, "mutation { ping }");

        assertEquals(Map.of("ping", "pong"), data(response));
        assertEquals(Map.of(), errors(response));
    }

    @Test
    void onlyAnAdministratorMayIntrospectTheSchema() {
        String query = "{ __schema { queryType { name } } }";

        Map<String, Object> root = execute("root", query);
        assertEquals(Map.of("__schema", Map.of("queryType", Map.of("name", "Query"))), data(root));

        Map<String, Object> alice = execute("alice", query);
        assertTrue(alice.get("errors").toString().contains("IntrospectionDisabled"), alice::toString);
        assertTrue(alice.get("data") == null || data(alice).get("__schema") == null);

        // __typename stays available
        assertEquals(Map.of("__typename", "Query"), data(execute(null, "{ __typename }")));
    }

    @Test
    void theAccessAnnotationsOfAPropertyOrOfItsTypeAreChecked() {
        String query = "{ account { owner balance } profile { name email } }";

        Map<String, Object> anonymous = execute(null, query);
        assertEquals(Map.of("account", map("owner", "alice", "balance", null), "profile", map("name", "alice", "email", null)),
                data(anonymous));
        assertEquals(Map.of("account.balance", "UNAUTHORIZED", "profile.email", "UNAUTHORIZED"), errorsByPath(anonymous));

        Map<String, Object> alice = execute("alice", query);
        assertEquals(Map.of("account", map("owner", "alice", "balance", null), "profile", map("name", "alice", "email", "alice@example.com")),
                data(alice));
        assertEquals(Map.of("account.balance", "FORBIDDEN"), errorsByPath(alice));

        Map<String, Object> root = execute("root", query);
        assertEquals(Map.of("account", map("owner", "alice", "balance", 100), "profile", map("name", "alice", "email", "alice@example.com")),
                data(root));
        assertEquals(Map.of(), errorsByPath(root));
    }

    @Test
    void theAccessAnnotationsThatAPropertyInheritsAndOfABatchedFieldAreChecked() {
        String query = "{ ledgers { auditor total } }";

        Map<String, Object> alice = execute("alice", query);
        assertEquals(Map.of("ledgers", List.of(map("auditor", null, "total", null), map("auditor", null, "total", null))), data(alice));
        assertEquals(Map.of("ledgers.0.auditor", "FORBIDDEN", "ledgers.0.total", "FORBIDDEN",
                "ledgers.1.auditor", "FORBIDDEN", "ledgers.1.total", "FORBIDDEN"), errorsByPath(alice));

        Map<String, Object> root = execute("root", query);
        assertEquals(Map.of("ledgers", List.of(map("auditor", "eve", "total", 5), map("auditor", "mallory", "total", 5))), data(root));
        assertEquals(Map.of(), errorsByPath(root));
    }

    @Test
    void anAuthenticationParameterIsBoundFromTheRequest() {
        String query = "{ whoami maybe optional principal }";

        Map<String, Object> alice = execute("alice", query);
        assertEquals(Map.of("whoami", "alice", "maybe", "alice", "optional", "alice", "principal", "alice"), data(alice));
        assertEquals(Map.of(), errors(alice));

        Map<String, Object> anonymous = execute(null, query);
        assertEquals(Map.of("maybe", "anonymous", "optional", "anonymous", "principal", "anonymous"), withoutNulls(data(anonymous)));
        assertEquals(Map.of("whoami", "UNAUTHORIZED"), errors(anonymous));
    }

    @Test
    @SuppressWarnings("unchecked")
    void anAuthenticationParameterIsBoundFromTheRequestThatOpenedAGraphQLWsConnection() throws Exception {
        String query = "{ whoami maybe optional principal }";
        assertEquals(Map.of("data", Map.of("whoami", "alice", "maybe", "alice", "optional", "alice", "principal", "alice")),
                webSocketOperation("alice", query));

        Map<?, ?> anonymous = webSocketOperation(null, query);
        assertTrue(anonymous.get("errors").toString().contains("UNAUTHORIZED"), anonymous::toString);
        Map<String, Object> data = new HashMap<>((Map<String, Object>) anonymous.get("data"));
        assertEquals(Map.of("maybe", "anonymous", "optional", "anonymous", "principal", "anonymous"), withoutNulls(data));
    }

    /**
     * Executes an operation on a new graphql-ws connection, opened by the given user.
     *
     * @return the payload of the result
     */
    private Map<?, ?> webSocketOperation(String user, String query) throws Exception {
        MutableHttpRequest<?> upgrade = HttpRequest.GET("/graphql-ws");
        if (user != null) {
            upgrade.basicAuth(user, "secret");
        }
        try (WebSocketClient webSocketClient = server.getApplicationContext().createBean(WebSocketClient.class, server.getURI());
             GraphQLWsTestClient ws = Mono.from(webSocketClient.connect(GraphQLWsTestClient.class, upgrade)).block()) {
            ws.send(json.writeValueAsString(Map.of("type", "connection_init")));
            assertTrue(ws.next().contains("connection_ack"));
            ws.send(json.writeValueAsString(Map.of("id", "1", "type", "subscribe", "payload", Map.of("query", query))));
            Map<?, ?> next = json.readValue(ws.next(), Map.class);
            assertEquals("next", next.get("type"), next::toString);
            return (Map<?, ?>) next.get("payload");
        }
    }

    private static Map<String, Object> map(String key1, Object value1, String key2, Object value2) {
        Map<String, Object> map = new HashMap<>();
        map.put(key1, value1);
        map.put(key2, value2);
        return map;
    }

    /**
     * The classification of each error, by the path of its field.
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> errorsByPath(Map<String, Object> response) {
        Map<String, Object> errors = new HashMap<>();
        for (Map<String, Object> error : (List<Map<String, Object>>) response.getOrDefault("errors", List.of())) {
            List<Object> path = (List<Object>) error.get("path");
            Map<String, Object> extensions = (Map<String, Object>) error.get("extensions");
            errors.put(path.stream().map(String::valueOf).collect(Collectors.joining(".")), extensions.get("classification"));
        }
        return errors;
    }

    private Map<String, Object> execute(String user, String query) {
        MutableHttpRequest<?> request = HttpRequest.POST("/graphql", Map.of("query", query));
        if (user != null) {
            request.basicAuth(user, "secret");
        }
        try {
            return client.toBlocking().retrieve(request, Map.class);
        } catch (HttpClientResponseException e) {
            return e.getResponse().getBody(Map.class).orElseThrow(() -> e);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> data(Map<String, Object> response) {
        return (Map<String, Object>) response.get("data");
    }

    private static Map<String, Object> withoutNulls(Map<String, Object> data) {
        Map<String, Object> values = new HashMap<>(data);
        values.values().removeIf(java.util.Objects::isNull);
        return values;
    }

    /**
     * The classification of the error of each field, by the field's name.
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> errors(Map<String, Object> response) {
        Map<String, Object> errors = new HashMap<>();
        for (Map<String, Object> error : (List<Map<String, Object>>) response.getOrDefault("errors", List.of())) {
            List<Object> path = (List<Object>) error.get("path");
            Map<String, Object> extensions = (Map<String, Object>) error.get("extensions");
            errors.put(String.valueOf(path.get(0)), extensions.get("classification"));
        }
        return errors;
    }
}
