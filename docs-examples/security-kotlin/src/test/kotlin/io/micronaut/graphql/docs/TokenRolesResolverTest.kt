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
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import io.micronaut.websocket.WebSocketClient
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import reactor.core.publisher.Mono

@MicronautTest
class TokenRolesResolverTest {

    @Inject
    lateinit var server: EmbeddedServer

    @Inject
    lateinit var json: JsonMapper

    @Test
    fun aGraphQLWsConnectionHasTheRolesOfTheTokenOfItsConnectionInitMessage() {
        assertTrue(operation("token-root", "{ accounts }").contains("\"accounts\":42"))
        assertTrue(operation("token-alice", "{ accounts }").contains("FORBIDDEN"))
        assertTrue(operation("token-unknown", "{ accounts }").contains("UNAUTHORIZED"))
    }

    /**
     * @return the first message the server answers an operation with, on a new graphql-ws connection
     */
    private fun operation(token: String, query: String): String =
        server.applicationContext.createBean(WebSocketClient::class.java, server.uri).use { client ->
            Mono.from(client.connect(GraphQLWsTestClient::class.java, "/graphql-ws")).block()!!.use { ws ->
                ws.send(json.writeValueAsString(mapOf("type" to "connection_init", "payload" to mapOf("token" to token))))
                assertTrue(ws.next().contains("connection_ack"))
                ws.send(json.writeValueAsString(mapOf("id" to "1", "type" to "subscribe", "payload" to mapOf("query" to query))))
                ws.next()
            }
        }
}
