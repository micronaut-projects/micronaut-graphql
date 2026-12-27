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
package example.kotlin

import graphql.ExecutionResult
import io.micronaut.core.type.Argument
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.http.HttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.context.ServerRequestContext
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux
import java.util.concurrent.CompletionStage
import java.util.concurrent.TimeUnit
import java.util.function.Supplier

@MicronautTest
@Timeout(20)
class ResumedApiTest {

    @Inject
    @field:Client("/")
    lateinit var client: HttpClient

    @Inject
    lateinit var executor: GraphQLExecutor

    @Test
    fun aResumedSuspendFunctionReadsTheRequest() {
        assertEquals(mapOf("resumedValue" to "Ada at /graphql"), query("{ resumedValue }"))
    }

    @Test
    fun aFlowThatAResumedSuspendFunctionReturnsReadsTheRequest() {
        assertEquals(mapOf("resumedFlow" to listOf("Ada at /graphql", "Ada at /graphql")), query("{ resumedFlow }"))
    }

    @Test
    fun aFluxThatAResumedSuspendFunctionReturnsReadsTheRequest() {
        assertEquals(mapOf("resumedFlux" to listOf("Ada at /graphql")), query("{ resumedFlux }"))
    }

    @Test
    fun aResumedBatchedSuspendFunctionReadsTheRequest() {
        assertEquals(notes("resumedNote"), query("{ shelf { resumedNote } }"))
    }

    @Test
    fun aFlowThatAResumedBatchedSuspendFunctionReturnsReadsTheRequest() {
        assertEquals(notes("resumedFlowNote"), query("{ shelf { resumedFlowNote } }"))
    }

    @Test
    fun aFluxThatAResumedBatchedSuspendFunctionReturnsReadsTheRequest() {
        assertEquals(notes("resumedFluxNote"), query("{ shelf { resumedFluxNote } }"))
    }

    @Test
    fun theEventsOfAFlowThatAResumedSuspendFunctionReturnsReadTheRequest() {
        assertEquals(
            listOf(mapOf("resumedFlowEvents" to "Ada at /events"), mapOf("resumedFlowEvents" to "Ada at /events")),
            events("subscription { resumedFlowEvents }")
        )
    }

    @Test
    fun theEventsOfAFluxThatAResumedSuspendFunctionReturnsReadTheRequest() {
        assertEquals(listOf(mapOf("resumedFluxEvents" to "Ada at /events")), events("subscription { resumedFluxEvents }"))
    }

    @Test
    fun aSuspendFunctionThatRunsOnAnExecutorResumesOnIt() {
        val (started, resumed) = threads("executorThreads")

        assertEquals(started, resumed)
    }

    @Test
    fun aSuspendFunctionThatSwitchesToTheDefaultDispatcherLeavesTheThreadThatCallsIt() {
        val (called, switched) = threads("switchedThreads")

        assertNotEquals("DefaultDispatcher-worker", called)
        assertEquals("DefaultDispatcher-worker", switched)
    }

    /**
     * The names of the threads without their numbers, nor that of the coroutine.
     */
    private fun threads(field: String): List<String> =
        ((query("{ $field }") as Map<*, *>)[field] as List<*>).map { it.toString().replace(Regex("(-\\d+)+( @.*)?$"), "") }

    private fun notes(field: String) = mapOf(
        "shelf" to listOf(
            mapOf(field to "Dune: Ada at /graphql"),
            mapOf(field to "Dune Messiah: Ada at /graphql")
        )
    )

    private fun query(query: String): Any? {
        val response = client.toBlocking().retrieve(
            HttpRequest.POST("/graphql", mapOf("query" to query)).header("X-Caller", "Ada"),
            Argument.mapOf(String::class.java, Any::class.java)
        )
        assertEquals(null, response["errors"])
        return response["data"]
    }

    /**
     * Subscribes to the events on the thread that completes the result, as a transport does.
     */
    private fun events(subscription: String): List<Any?> {
        val request = HttpRequest.GET<Any>("/events").header("X-Caller", "Ada")
        val events: CompletionStage<List<ExecutionResult>> = ServerRequestContext.with(request, Supplier {
            executor.execute(GraphQLRequest.builder(subscription).build()).thenCompose { result ->
                assertEquals(emptyList<Any>(), result.errors)
                Flux.from(result.getData<Publisher<ExecutionResult>>()!!).collectList().toFuture()
            }
        })
        return events.toCompletableFuture().get(10, TimeUnit.SECONDS).map {
            assertEquals(emptyList<Any>(), it.errors)
            it.getData<Any>()
        }
    }
}
