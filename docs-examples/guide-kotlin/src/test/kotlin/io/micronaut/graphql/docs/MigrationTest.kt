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

import io.micronaut.context.ApplicationContext
import io.micronaut.context.exceptions.BeanInstantiationException
import io.micronaut.core.type.Argument
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.runtime.server.EmbeddedServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * What the page on moving from Micronaut GraphQL Tools says about the traps.
 */
class MigrationTest {

    @Test
    fun aDirectiveThatReadsWhatTheFetcherReturnsReadsAFuture() {
        val data = data(mapOf(), "{ shout shoutBeforeMoving }")

        assertEquals("HELLO", data["shout"])
        assertTrue(data["shoutBeforeMoving"].toString().startsWith("JAVA.UTIL.CONCURRENT.COMPLETABLEFUTURE@"))
    }

    @Test
    fun anAsynchronousMethodRunsOnTheEventLoopUnlessItSaysWhere() {
        val data = data(mapOf(), "{ resolverThread blockingResolverThread }")

        assertTrue(onEventLoop(data["resolverThread"]), data.toString())
        assertFalse(onEventLoop(data["blockingResolverThread"]), data.toString())
    }

    @Test
    fun withATimeoutTheOperationStartsOffTheEventLoop() {
        val data = data(mapOf("graphql.execution.timeout" to "10s"), "{ resolverThread }")

        assertFalse(onEventLoop(data["resolverThread"]), data.toString())
    }

    @Test
    fun aSchemaThatCannotBeBuiltFailsEveryRequest() {
        val e = assertThrows(HttpClientResponseException::class.java) {
            data(mapOf("spec.unregistered-scalar" to true), "{ shout }")
        }

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, e.status)
    }

    @Test
    fun withTheCheckItStopsTheStart() {
        val properties = mapOf<String, Any>("spec.unregistered-scalar" to true, "spec.name" to "SchemaCheckTest")

        assertThrows(BeanInstantiationException::class.java) { ApplicationContext.run(properties).close() }
    }

    private fun onEventLoop(thread: Any?) = thread.toString().contains("eventloop", ignoreCase = true)

    @Suppress("UNCHECKED_CAST")
    private fun data(properties: Map<String, Any>, query: String): Map<String, Any> =
        ApplicationContext.run(EmbeddedServer::class.java, properties).use { server ->
            server.applicationContext.createBean(HttpClient::class.java, server.url).use { client ->
                val response = client.toBlocking().retrieve(
                    HttpRequest.POST("/graphql", mapOf("query" to query)),
                    Argument.mapOf(String::class.java, Any::class.java))
                response["data"] as Map<String, Any>
            }
        }
}
