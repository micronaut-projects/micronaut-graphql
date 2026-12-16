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
import io.micronaut.core.type.Argument
import io.micronaut.http.HttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.json.JsonMapper
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.security.authentication.Authentication
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import io.micronaut.websocket.WebSocketClient
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import reactor.core.publisher.Mono

@MicronautTest
class UserApiTest {

    @Inject
    @field:Client("/")
    lateinit var client: HttpClient

    @Inject
    lateinit var server: EmbeddedServer

    @Inject
    lateinit var json: JsonMapper

    @Inject
    lateinit var tester: GraphQLTester

    @Test
    fun aResolverTakesTheUserOfTheRequest() {
        val root = query("root", "{ account { owner balance } }")
        assertTrue(root.contains("\"owner\":\"root\"") && root.contains("\"balance\":100"), root)
        assertTrue(query(null, "{ account { owner } }").contains("UNAUTHORIZED"))
        assertTrue(query(null, "{ greeting }").contains("\"greeting\":\"Hello\""))
        assertTrue(query("alice", "{ greeting }").contains("\"greeting\":\"Hello alice\""))
    }

    @Test
    fun onlyAnAdministratorMayReadTheBalanceOfAnAccount() {
        val alice = query("alice", "{ account { owner balance } }")
        assertTrue(alice.contains("\"owner\":\"alice\"") && alice.contains("\"balance\":null") && alice.contains("FORBIDDEN"), alice)
    }

    @Test
    fun theUserOfAGraphQLWsConnectionIsThatOfItsToken() {
        assertTrue(query("alice", "{ me }").contains("\"me\":\"alice\""))
        assertTrue(query(null, "{ me }").contains("\"me\":null"))
        assertTrue(operation("token-alice", "{ me }").contains("\"me\":\"alice\""))
        assertNoUser(operation("token-unknown", "{ me }"))
        assertNoUser(operation(42, "{ me }"))
    }

    @Test
    fun theTesterRunsRequestsAsAUser() {
        // tag::users[]
        tester.document("{ accounts }") // <1>
            .execute()
            .errors()
            .expect { error -> error.classification() == "UNAUTHORIZED" }

        tester.withUser("root", "ADMIN") // <2>
            .document("{ accounts }")
            .execute()
            .path("accounts").entity(Int::class.java).isEqualTo(42)

        tester.withUser(Authentication.build("alice", listOf("USER"))) // <3>
            .document("{ whoami }")
            .execute()
            .path("whoami").entity(String::class.java).isEqualTo("alice")
        // end::users[]
    }

    private fun query(user: String?, document: String): String {
        val request = HttpRequest.POST("/graphql", mapOf("query" to document))
        if (user != null) {
            request.basicAuth(user, "secret")
        }
        return client.toBlocking().retrieve(request)
    }

    /**
     * @return the first message the server answers an operation with, on a new graphql-ws connection
     */
    /**
     * Asserts that a message has no user for me, and no errors, as a failed resolver would also give null.
     */
    @Suppress("UNCHECKED_CAST")
    private fun assertNoUser(message: String) {
        val next = json.readValue(message, Argument.mapOf(String::class.java, Any::class.java))!!
        val payload = next["payload"] as Map<String, Any?>
        val data = payload["data"] as Map<String, Any?>
        assertTrue(data.containsKey("me"), message)
        assertNull(data["me"], message)
        assertFalse(payload.containsKey("errors"), message)
    }

    private fun operation(token: Any, query: String): String =
        server.applicationContext.createBean(WebSocketClient::class.java, server.uri).use { client ->
            Mono.from(client.connect(GraphQLWsTestClient::class.java, "/graphql-ws")).block()!!.use { ws ->
                ws.send(json.writeValueAsString(mapOf("type" to "connection_init", "payload" to mapOf("token" to token))))
                assertTrue(ws.next().contains("connection_ack"))
                ws.send(json.writeValueAsString(mapOf("id" to "1", "type" to "subscribe", "payload" to mapOf("query" to query))))
                ws.next()
            }
        }
}
