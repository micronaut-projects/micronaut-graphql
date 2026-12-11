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

import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Test

@MicronautTest
class LibraryApiTest {

    @Inject
    lateinit var tester: GraphQLTester

    @Test
    fun resolvesTheSchemaWithTheAnnotatedMethods() {
        tester.document("{ book(id: \"1\") { title author { name } } }")
            .execute()
            .path("book.author.name").entity(String::class.java).isEqualTo("Iain M. Banks")

        tester.document("mutation { addBook(input: {title: \"Provenance\", pages: 447, authorId: \"leckie\"}) { id author { name } } }")
            .execute()
            .path("addBook.author.name").entity(String::class.java).isEqualTo("Ann Leckie")
    }

    @Test
    fun anOmittedInputFieldKeepsTheCurrentValue() {
        val response = tester.document("mutation { updateBook(id: \"2\", patch: {pages: 400}) { title pages } }")
            .execute()
        response.path("updateBook.title").entity(String::class.java).isEqualTo("Ancillary Justice")
        response.path("updateBook.pages").entity(Int::class.java).isEqualTo(400)
    }
}
