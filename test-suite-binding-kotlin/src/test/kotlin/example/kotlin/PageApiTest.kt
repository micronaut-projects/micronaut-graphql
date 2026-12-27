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

import graphql.GraphQL
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@MicronautTest
class PageApiTest {

    @Inject
    lateinit var graphQL: GraphQL

    @Test
    fun aConnectionResolvesItsFields() {
        val result = graphQL.execute(
            "{ events(first: 2) { edges { node { name } cursor } pageInfo { hasNextPage hasPreviousPage startCursor endCursor } } }"
        )

        assertEquals(emptyList<Any>(), result.errors)
        assertEquals(
            mapOf(
                "events" to mapOf(
                    "edges" to listOf(
                        mapOf("node" to mapOf("name" to "Opening"), "cursor" to "opening"),
                        mapOf("node" to mapOf("name" to "Talk"), "cursor" to "talk")
                    ),
                    "pageInfo" to mapOf(
                        "hasNextPage" to true, "hasPreviousPage" to false,
                        "startCursor" to "opening", "endCursor" to "talk"
                    )
                )
            ),
            result.getData<Any>()
        )
    }
}
