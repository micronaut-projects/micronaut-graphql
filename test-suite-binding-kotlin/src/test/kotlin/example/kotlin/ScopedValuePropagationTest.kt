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

import io.micronaut.context.annotation.Property
import io.micronaut.core.propagation.PropagatedContextConfiguration
import io.micronaut.core.type.Argument
import io.micronaut.http.HttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

@MicronautTest
@Property(name = "micronaut.propagation", value = "SCOPED_VALUE")
class ScopedValuePropagationTest {

    @Inject
    @field:Client("/")
    lateinit var client: HttpClient

    @Test
    @Timeout(20)
    fun aSuspendResolverThatSuspendsResolvesWithScopedValuePropagation() {
        assertEquals(PropagatedContextConfiguration.Mode.SCOPED_VALUE, PropagatedContextConfiguration.get())
        val response = client.toBlocking().retrieve(
            HttpRequest.POST("/graphql", mapOf("query" to "{ greeting(name: \"Kotlin\") }")),
            Argument.mapOf(String::class.java, Any::class.java)
        )
        assertEquals(null, response["errors"])
        assertEquals(mapOf("greeting" to "Hello Kotlin"), response["data"])
    }

    @Test
    @Timeout(20)
    fun aSuspendResolverResumedByAnotherDispatcherSeesTheRequest() {
        assertEquals(PropagatedContextConfiguration.Mode.SCOPED_VALUE, PropagatedContextConfiguration.get())
        val response = client.toBlocking().retrieve(
            HttpRequest.POST("/graphql", mapOf("query" to "{ dispatchedGreeting(name: \"Kotlin\") }")),
            Argument.mapOf(String::class.java, Any::class.java)
        )
        assertEquals(null, response["errors"])
        assertEquals(mapOf("dispatchedGreeting" to "Hello Kotlin from /graphql"), response["data"])
    }

    @Test
    @Timeout(20)
    fun aResumedSuspendResolverSeesTheRequest() {
        assertEquals(PropagatedContextConfiguration.Mode.SCOPED_VALUE, PropagatedContextConfiguration.get())
        val response = client.toBlocking().retrieve(
            HttpRequest.POST("/graphql", mapOf("query" to "{ resumedValue resumedFlow }")).header("X-Caller", "Ada"),
            Argument.mapOf(String::class.java, Any::class.java)
        )
        assertEquals(null, response["errors"])
        assertEquals(
            mapOf("resumedValue" to "Ada at /graphql", "resumedFlow" to listOf("Ada at /graphql", "Ada at /graphql")),
            response["data"]
        )
    }

    companion object {
        @JvmStatic
        @AfterAll
        fun reset() = PropagatedContextConfiguration.reset()
    }
}
