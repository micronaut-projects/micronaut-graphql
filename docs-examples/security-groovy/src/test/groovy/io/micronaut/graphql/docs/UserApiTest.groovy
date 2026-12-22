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
package io.micronaut.graphql.docs

import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.http.HttpRequest
import io.micronaut.core.type.Argument
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.json.JsonMapper
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.security.authentication.Authentication
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import io.micronaut.websocket.WebSocketClient
import jakarta.inject.Inject
import reactor.core.publisher.Mono
import spock.lang.Specification

@MicronautTest
class UserApiTest extends Specification {

    @Inject
    @Client("/")
    HttpClient client

    @Inject
    EmbeddedServer server

    @Inject
    JsonMapper json

    @Inject
    GraphQLTester tester

    void "a resolver takes the user of the request"() {
        when:
        String root = query("root", "{ account { owner balance } }")

        then:
        root.contains('"owner":"root"') && root.contains('"balance":100')
        query(null, "{ account { owner } }").contains("UNAUTHORIZED")
        query(null, "{ greeting }").contains('"greeting":"Hello"')
        query("alice", "{ greeting }").contains('"greeting":"Hello alice"')
    }

    void "only an administrator may read the balance of an account"() {
        when:
        String alice = query("alice", "{ account { owner balance } }")

        then:
        alice.contains('"owner":"alice"') && alice.contains('"balance":null') && alice.contains("FORBIDDEN")
    }

    void "the user of a graphql-ws connection is that of its token"() {
        expect:
        query("alice", "{ me }").contains('"me":"alice"')
        query(null, "{ me }").contains('"me":null')
        operation("token-alice", "{ me }").contains('"me":"alice"')
        noUser(operation("token-unknown", "{ me }"))
        noUser(operation(42, "{ me }"))
    }

    void "the tester runs requests as a user"() {
        expect:
        // tag::users[]
        tester.document("{ accounts }") // <1>
            .execute()
            .errors()
            .expect { it.classification() == "UNAUTHORIZED" }

        tester.withUser("root", "ADMIN") // <2>
            .document("{ accounts }")
            .execute()
            .path("accounts").entity(Integer).isEqualTo(42)

        tester.withUser(Authentication.build("alice", ["USER"])) // <3>
            .document("{ whoami }")
            .execute()
            .path("whoami").entity(String).isEqualTo("alice")
        // end::users[]
    }

    private String query(String user, String document) {
        def request = HttpRequest.POST("/graphql", [query: document])
        if (user != null) {
            request.basicAuth(user, "secret")
        }
        client.toBlocking().retrieve(request)
    }

    /**
     * @return the first message the server answers an operation with, on a new graphql-ws connection
     */
    private String operation(Object token, String query) {
        server.applicationContext.createBean(WebSocketClient, server.URI).withCloseable { WebSocketClient webSocketClient ->
            Mono.from(webSocketClient.connect(GraphQLWsTestClient, "/graphql-ws")).block().withCloseable { GraphQLWsTestClient ws ->
                ws.send(json.writeValueAsString([type: "connection_init", payload: [token: token]]))
                assert ws.next().contains("connection_ack")
                ws.send(json.writeValueAsString([id: "1", type: "subscribe", payload: [query: query]]))
                ws.next()
            }
        }
    }

    /**
     * @return whether a message has no user for me, and no errors, as a failed resolver would also give null
     */
    private boolean noUser(String message) {
        Map payload = json.readValue(message, Argument.of(Map)).payload as Map
        return payload.data.containsKey("me") && payload.data.me == null && !payload.containsKey("errors")
    }
}
