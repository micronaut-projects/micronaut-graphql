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

// tag::imports[]
import graphql.ExecutionResult
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
// end::imports[]
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@MicronautTest
class GraphQLExecutorTest {

    // tag::executor[]
    @Inject
    lateinit var executor: GraphQLExecutor

    // end::executor[]
    @Test
    fun executesARequest() {
        // tag::execute[]
        val result: ExecutionResult = executor.execute(GraphQLRequest.builder("{ books { title } }").build())
            .toCompletableFuture()
            .join()
        // end::execute[]
        val data = result.getData<Map<String, List<Map<String, Any>>>>()!!
        assertEquals("Excession", data["books"]!![0]["title"])
    }
}
