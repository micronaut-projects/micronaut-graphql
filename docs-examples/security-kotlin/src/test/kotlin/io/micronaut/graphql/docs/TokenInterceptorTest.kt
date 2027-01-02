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

import graphql.GraphQLContext
import io.micronaut.context.annotation.Property
import io.micronaut.context.annotation.Requires
import io.micronaut.graphql.ws.GraphQLWsConnectionInterceptor
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.json.JsonMapper
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.security.authentication.Authentication
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import io.micronaut.websocket.WebSocketClient
import io.micronaut.websocket.WebSocketSession
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.reactivestreams.Publisher
import reactor.core.publisher.Mono
import java.lang.reflect.Proxy

@MicronautTest
@Property(name = "spec.name", value = "TokenInterceptorTest")
class TokenInterceptorTest {

    @Inject
    lateinit var server: EmbeddedServer

    @Inject
    lateinit var json: JsonMapper

    @Inject
    lateinit var interceptor: TokenInterceptor

    @Test
    fun theUserOfTheOperationsOfAConnectionIsThatOfItsToken() {
        assertTrue(operation("token-alice", "{ me }").contains("\"me\":\"alice\""))
        assertTrue(operation("token-root", "{ me accounts }").contains("\"accounts\":42"))
    }

    @Test
    fun aConnectionWithAnUnknownTokenIsRejected() {
        val context = GraphQLContext.newContext().build()
        val ack = Mono.from(interceptor.onConnectionInit(mapOf("token" to "nope"), unusedSession(), context))
        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(HttpStatusException::class.java) { ack.block() }.status)
        assertFalse(context.hasKey(GraphQLWsConnectionInterceptor.PRINCIPAL_CONTEXT_KEY))
    }

    /**
     * @return a session that fails when it is used: the interceptor keeps nothing in it
     */
    private fun unusedSession(): WebSocketSession =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(WebSocketSession::class.java)) { _, method, _ ->
            throw AssertionError("The interceptor called ${method.name}")
        } as WebSocketSession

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

/**
 * Validates the tokens of the example.
 */
@Singleton
@Requires(property = "spec.name", value = "TokenInterceptorTest")
class KnownTokens(private val tokens: Tokens) : TokenValidator {

    override fun validate(token: String): Publisher<Authentication> =
        Mono.justOrEmpty(tokens.user(token)).map { Authentication.build(it, tokens.roles(token)!!) }
}
