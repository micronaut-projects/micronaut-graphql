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
import graphql.GraphQL
import graphql.GraphQLContext
import graphql.schema.DataFetchingEnvironmentImpl
import graphql.schema.FieldCoordinates
import io.micronaut.context.ApplicationContext
import io.micronaut.core.type.Argument
import io.micronaut.graphql.GraphQLErrorType
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.http.HttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.json.JsonMapper
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux

@MicronautTest
class KotlinApiTest {

    @Inject
    @field:Client("/")
    lateinit var client: HttpClient

    @Inject
    lateinit var executor: GraphQLExecutor

    @Inject
    lateinit var graphQL: GraphQL

    @Test
    fun cancellingTheStageOfASuspendResolverCancelsItsCoroutine() {
        KotlinApi.started = CountDownLatch(1)
        KotlinApi.cancelled = CountDownLatch(1)
        val schema = graphQL.graphQLSchema
        val definition = schema.queryType.getFieldDefinition("slowGreeting")
        val fetcher = schema.codeRegistry.getDataFetcher(FieldCoordinates.coordinates("Query", "slowGreeting"), definition)
        val environment = DataFetchingEnvironmentImpl.newDataFetchingEnvironment()
            .graphQLContext(GraphQLContext.newContext().build())
            .fieldDefinition(definition)
            .fieldType(definition.type)
            .build()

        val stage = fetcher.get(environment) as CompletableFuture<*>
        assertTrue(KotlinApi.started.await(5, TimeUnit.SECONDS))
        stage.cancel(false)

        assertTrue(KotlinApi.cancelled.await(5, TimeUnit.SECONDS))
    }

    @Test
    @Timeout(30)
    fun aFieldTimeoutCancelsASuspendResolverAndLeavesADeferredAlone() {
        KotlinApi.cancelled = CountDownLatch(1)
        KotlinApi.shared = CompletableDeferred()
        ApplicationContext.run(mapOf<String, Any>("graphql.execution.field-timeout" to "200ms")).use { context ->
            val timed = context.getBean(GraphQLExecutor::class.java)
            for (field in listOf("sharedGreeting", "slowGreeting")) {
                val result = timed.execute(GraphQLRequest.builder("{ $field }").build()).toCompletableFuture().get()
                assertEquals(listOf(GraphQLErrorType.TIMEOUT), result.errors.map { it.errorType })
            }
            assertTrue(KotlinApi.cancelled.await(10, TimeUnit.SECONDS))
            assertFalse(KotlinApi.shared.isCancelled)
        }
    }

    @Test
    fun aMutationRootNamedByASchemaExtensionIsBound() {
        val response = client.toBlocking().retrieve(
            HttpRequest.POST("/graphql", mapOf("query" to "mutation { shout(text: \"hi\") }")),
            Argument.mapOf(String::class.java, Any::class.java)
        )

        assertEquals(null, response["errors"])
        assertEquals(mapOf("shout" to "HI"), response["data"])
    }

    @Test
    fun suspendFunctionsResolveFields() {
        val response = client.toBlocking().retrieve(
            HttpRequest.POST("/graphql", mapOf("query" to "{ greeting(name: \"Kotlin\") deferredGreeting(name: \"Async\") shelf { title subtitle blurb note } }")),
            Argument.mapOf(String::class.java, Any::class.java)
        )

        assertEquals(null, response["errors"])
        assertEquals(
            mapOf(
                "greeting" to "Hello Kotlin",
                "deferredGreeting" to "Deferred Async",
                "shelf" to listOf(
                    mapOf("title" to "Dune", "subtitle" to null, "blurb" to "Dune is a classic", "note" to "Dune note"),
                    mapOf("title" to "Dune Messiah", "subtitle" to "Book two", "blurb" to "Dune Messiah is a classic", "note" to "Dune Messiah note")
                )
            ),
            response["data"]
        )
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    fun aLazyDeferredIsStarted() {
        val response = client.toBlocking().retrieve(
            HttpRequest.POST("/graphql", mapOf("query" to "{ lazyGreeting(name: \"Kotlin\") }")),
            Argument.mapOf(String::class.java, Any::class.java)
        )

        assertEquals(null, response["errors"])
        assertEquals(mapOf("lazyGreeting" to "Lazy Kotlin"), response["data"])
    }

    @Test
    fun aBatchedResolverReturnsADeferredMap() {
        val response = client.toBlocking().retrieve(
            HttpRequest.POST("/graphql", mapOf("query" to "{ shelf { title tagline } }")),
            Argument.mapOf(String::class.java, Any::class.java)
        )

        assertEquals(null, response["errors"])
        assertEquals(
            mapOf("shelf" to listOf(
                mapOf("title" to "Dune", "tagline" to "Dune tagline"),
                mapOf("title" to "Dune Messiah", "tagline" to "Dune Messiah tagline")
            )),
            response["data"]
        )
    }

    @Test
    fun anEnumUsedOnlyAsATypeArgumentIsReadAndWritten() {
        val response = client.toBlocking().retrieve(
            HttpRequest.POST("/graphql", mapOf("query" to "{ read: opposite(marked: {mark: READ}) { mark } unread: opposite(marked: {mark: UNREAD, others: [READ, UNREAD]}) { mark others } reversed(shades: [LIGHT, DARK]) }")),
            Argument.mapOf(String::class.java, Any::class.java)
        )

        assertEquals(null, response["errors"])
        assertEquals(
            mapOf(
                "read" to mapOf("mark" to "UNREAD"),
                "unread" to mapOf("mark" to "READ", "others" to listOf("UNREAD", "READ")),
                "reversed" to listOf("DARK", "LIGHT")
            ),
            response["data"]
        )
    }

    @Test
    fun anEnumUsedOnlyInAnOpenClassOfAListIsReadAndWritten() {
        val response = client.toBlocking().retrieve(
            HttpRequest.POST("/graphql", mapOf("query" to "{ toggled(drafts: [{state: OPEN}, {state: CLOSED}]) { state } }")),
            Argument.mapOf(String::class.java, Any::class.java)
        )

        assertEquals(null, response["errors"])
        assertEquals(mapOf("toggled" to listOf(mapOf("state" to "CLOSED"), mapOf("state" to "OPEN"))), response["data"])
    }

    @Test
    fun anOmittedOptionalEnumTakesTheConstantOfItsDefaultValue() {
        val response = client.toBlocking().retrieve(
            HttpRequest.POST("/graphql", mapOf("query" to "{ omitted: ordered(by: {}) sent: ordered(by: {first: OLDEST}) }")),
            Argument.mapOf(String::class.java, Any::class.java)
        )

        assertEquals(null, response["errors"])
        assertEquals(mapOf("omitted" to "NEWEST", "sent" to "OLDEST"), response["data"])
    }

    @Test
    fun anOmittedInputFieldTakesItsKotlinDefault() {
        val response = client.toBlocking().retrieve(
            HttpRequest.POST("/graphql", mapOf("query" to "{ a: filtered(filter: {prefix: \"Dune\"}) b: filtered(filter: {prefix: \"Dune\", limit: 2, unit: \"#\"}) }")),
            Argument.mapOf(String::class.java, Any::class.java)
        )

        assertEquals(null, response["errors"])
        assertEquals(mapOf("a" to "Dune (default) x10", "b" to "Dune (default) #2"), response["data"])
    }

    @Test
    fun aKotlinInputClassIsRegisteredForReflectionOnItsConstructors() {
        // KSP writes the directory io.micronaut.graphql as io/micronaut/graphql, which native-image reads all the same
        val config = (javaClass.classLoader.getResource("META-INF/native-image/io.micronaut.graphql/inputs-kotlinBinding/reflect-config.json")
            ?: javaClass.classLoader.getResource("META-INF/native-image/io/micronaut/graphql/inputs-kotlinBinding/reflect-config.json"))
            ?.readText()

        val entries = JsonMapper.createDefault().readValue(config ?: "[]",
            Argument.listOf(Argument.mapOf(String::class.java, Any::class.java)))
        val entry = entries?.find { it["name"] == "example.kotlin.ShelfFilter" }

        // the runtime looks up the synthetic constructor that applies the default arguments
        assertEquals(true, entry?.get("allDeclaredConstructors"), config)
        assertEquals(true, entry?.get("queryAllDeclaredConstructors"), config)
    }

    @Test
    fun anExplicitNullInputFieldIsNullAndNotItsKotlinDefault() {
        val response = client.toBlocking().retrieve(
            HttpRequest.POST("/graphql", mapOf("query" to "{ a: filtered(filter: {prefix: \"Dune\", suffix: null}) b: filtered(filter: {prefix: \"Dune\", suffix: null, limit: null}) }")),
            Argument.mapOf(String::class.java, Any::class.java)
        )

        assertEquals(null, response["errors"])
        assertEquals(mapOf("a" to "Dune (null) x10", "b" to "Dune (null) xnull"), response["data"])
    }

    @Test
    fun anExplicitNullForAPropertyThatCannotBeNullTakesItsKotlinDefault() {
        val response = client.toBlocking().retrieve(
            HttpRequest.POST("/graphql", mapOf("query" to "{ omitted: filtered(filter: {prefix: \"Dune\"}) sent: filtered(filter: {prefix: \"Dune\", suffix: null, unit: null}) }")),
            Argument.mapOf(String::class.java, Any::class.java)
        )

        assertEquals(null, response["errors"])
        assertEquals(mapOf("omitted" to "Dune (default) x10", "sent" to "Dune (null) x10"), response["data"])
    }

    @Test
    fun anExplicitNullForATypeThatCannotBeNullTakesTheDefaultValueOfTheSchema() {
        val response = client.toBlocking().retrieve(
            HttpRequest.POST("/graphql", mapOf("query" to "{ omitted: stamped(stamp: {}) sent: stamped(stamp: {text: null, ink: null, note: null}, place: null) }")),
            Argument.mapOf(String::class.java, Any::class.java)
        )

        assertEquals(null, response["errors"])
        assertEquals(mapOf("omitted" to "Paid in black at the desk", "sent" to "Paid in black at the desk, note null"), response["data"])
    }

    @Test
    fun flowResolvesASubscription() {
        val result = executor.execute(GraphQLRequest.builder("subscription { ticks(count: 3) }").build())
            .toCompletableFuture().join()

        val events: Publisher<ExecutionResult> = result.getData<Publisher<ExecutionResult>>()!!
        val ticks = Flux.from(events)
            .map { event: ExecutionResult -> event.getData<Map<String, Any?>>()!!["ticks"] as Int }
            .collectList()
            .block()

        assertEquals(listOf(1, 2, 3), ticks)

        val suspendResult = executor.execute(GraphQLRequest.builder("subscription { suspendTicks(count: 2) }").build())
            .toCompletableFuture().join()

        val suspendEvents: Publisher<ExecutionResult> = suspendResult.getData<Publisher<ExecutionResult>>()!!
        val suspendTicks = Flux.from(suspendEvents)
            .map { event: ExecutionResult -> event.getData<Map<String, Any?>>()!!["suspendTicks"] as Int }
            .collectList()
            .block()

        assertEquals(listOf(1, 2), suspendTicks)
    }

    @Test
    fun theFormatOfAConstructorPropertyFormatsItsValue() {
        val response = client.toBlocking().retrieve(
            HttpRequest.POST("/graphql", mapOf("query" to "{ price { amount } }")),
            Argument.mapOf(String::class.java, Any::class.java)
        )

        assertEquals(null, response["errors"])
        // the pattern and the locale of the val's annotations, which Kotlin puts on the parameter
        assertEquals(mapOf("price" to mapOf("amount" to "1.234,50")), response["data"])
    }

    @Test
    fun kotlinDefaultParametersConstructorAnnotationsAndSuspendValidationWork() {
        val defaultsResponse = client.toBlocking().retrieve(
            HttpRequest.POST("/graphql", mapOf("query" to "{ search(filter: {}) { id label } }")),
            Argument.mapOf(String::class.java, Any::class.java)
        )

        assertEquals(null, defaultsResponse["errors"])
        assertEquals(
            mapOf("search" to mapOf("id" to "item-1", "label" to "all:10")),
            defaultsResponse["data"]
        )

        val invalidResponse = client.toBlocking().retrieve(
            HttpRequest.POST("/graphql", mapOf("query" to "{ search(filter: { limit: 0 }) { id label } }")),
            Argument.mapOf(String::class.java, Any::class.java)
        )

        val errors = invalidResponse["errors"] as List<*>
        assertEquals(1, errors.size)
        // reported by @Min, not by a failure to bind the input or to resolve the field
        val extensions = (errors[0] as Map<*, *>)["extensions"] as Map<*, *>
        assertEquals("BAD_REQUEST", extensions["classification"])
        assertEquals(
            listOf("filter.limit"),
            (extensions["violations"] as List<*>).map { (it as Map<*, *>)["path"] }
        )

        // the default applies when the query is left out, and a null query is not a String
        val nullQuery = org.junit.jupiter.api.assertThrows<io.micronaut.http.client.exceptions.HttpClientResponseException> {
            client.toBlocking().retrieve(
                HttpRequest.POST("/graphql", mapOf("query" to "{ search(filter: { query: null }) { id label } }")),
                Argument.mapOf(String::class.java, Any::class.java)
            )
        }
        assertEquals(422, nullQuery.status.code)
        val nullErrors = nullQuery.response.getBody(Argument.mapOf(String::class.java, Any::class.java)).orElseThrow()["errors"] as List<*>
        assertEquals("ValidationError", ((nullErrors[0] as Map<*, *>)["extensions"] as Map<*, *>)["classification"])
    }
}
