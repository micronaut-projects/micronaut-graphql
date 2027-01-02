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

import io.micronaut.context.annotation.Property
import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@MicronautTest
@Property(name = "spec.name", value = "BookErrorsTest")
class BookErrorsTest {

    @Inject
    lateinit var tester: GraphQLTester

    @Test
    fun aMethodTakesTheEnvironmentOfTheFieldThatFailed() {
        tester.document("mutation { updateBook(id: \"9\", patch: {pages: 1}) { title } }")
            .execute()
            .errors()
            .expect { error ->
                error.message == "No book 9" && error.path == listOf("updateBook")
                    && error.classification() == "DataFetchingException"
            }
            .verify()
    }

    @Test
    fun aMethodReturnsSeveralErrors() {
        tester.document("{ invalidBook { title } }")
            .execute()
            .errors()
            .satisfy { errors ->
                assertEquals(listOf("The title is blank", "The pages are negative"), errors.map { it.message })
                errors.forEach { error ->
                    assertEquals(listOf("invalidBook"), error.path)
                    assertEquals(1, error.locations.size)
                }
            }
    }
}
