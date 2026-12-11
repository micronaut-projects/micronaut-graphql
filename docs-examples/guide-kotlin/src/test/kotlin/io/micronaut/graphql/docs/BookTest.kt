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
import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.serde.annotation.Serdeable
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Test
// end::imports[]

// tag::clazz[]
@MicronautTest
class BookTest {

    @Inject
    lateinit var tester: GraphQLTester

    @Test
    fun books() {
        tester.document("{ books { title pages } }")
            .execute()
            .path("books").entityList(BookSummary::class.java).hasSize(2) // <1>
            .contains(BookSummary("Excession", 451))
    }

    @Test
    fun booksByName() {
        tester.documentName("books") // <2>
            .variable("first", 1)
            .execute()
            .path("books[0].title").entity(String::class.java).isEqualTo("Excession")
    }

    @Serdeable
    data class BookSummary(val title: String, val pages: Int)
}
// end::clazz[]
