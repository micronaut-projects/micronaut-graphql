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

import graphql.ExecutionInput
import graphql.GraphQL
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.Locale

@MicronautTest
class LetterApiTest {

    @Inject
    lateinit var graphQL: GraphQL

    @Test
    fun anExplicitNullTakesTheDefaultValueThatTheScalarGivesAnOmittedField() {
        // two languages, as one of them can be that of the JVM
        for (locale in listOf(Locale.ENGLISH, Locale.GERMAN)) {
            val result = graphQL.execute(
                ExecutionInput.newExecutionInput("{ omitted: postmarks(letters: [{}]) sent: postmarks(letters: [{sent: null, received: null}]) }")
                    .graphQLContext(mapOf("office" to "Berlin"))
                    .locale(locale)
                    .build()
            )

            assertEquals(emptyList<Any>(), result.errors)
            val postmarks = listOf("departed Berlin (${locale.language}), arrived Berlin (${locale.language})")
            assertEquals(mapOf("omitted" to postmarks, "sent" to postmarks), result.getData<Any>())
        }
    }
}
