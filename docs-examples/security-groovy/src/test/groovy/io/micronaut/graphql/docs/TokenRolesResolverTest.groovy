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

import io.micronaut.json.JsonMapper
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import io.micronaut.websocket.WebSocketClient
import jakarta.inject.Inject
import reactor.core.publisher.Mono
import spock.lang.Specification

@MicronautTest
class TokenRolesResolverTest extends Specification {

    @Inject
    EmbeddedServer server

    @Inject
    JsonMapper json

    void "a graphql-ws connection has the roles of the token of its connection_init message"() {
        expect:
        operation("token-root", "{ accounts }").contains('"accounts":42')
        operation("token-alice", "{ accounts }").contains("FORBIDDEN")
        operation("token-unknown", "{ accounts }").contains("UNAUTHORIZED")
    }

    /**
     * @return the first message the server answers an operation with, on a new graphql-ws connection
     */
    private String operation(String token, String query) {
        server.applicationContext.createBean(WebSocketClient, server.URI).withCloseable { WebSocketClient client ->
            Mono.from(client.connect(GraphQLWsTestClient, "/graphql-ws")).block().withCloseable { GraphQLWsTestClient ws ->
                ws.send(json.writeValueAsString([type: "connection_init", payload: [token: token]]))
                assert ws.next().contains("connection_ack")
                ws.send(json.writeValueAsString([id: "1", type: "subscribe", payload: [query: query]]))
                ws.next()
            }
        }
    }
}
