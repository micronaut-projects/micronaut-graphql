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
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import spock.lang.Specification
// end::imports[]

// tag::clazz[]
@MicronautTest
class BookTest extends Specification {

    @Inject
    GraphQLTester tester

    void "the books are listed"() {
        expect:
        tester.document("{ books { title pages } }")
            .execute()
            .path("books").entityList(BookSummary).hasSize(2) // <1>
            .contains(new BookSummary("Excession", 451))
    }

    void "the books are listed by a named document"() {
        expect:
        tester.documentName("books") // <2>
            .variable("first", 1)
            .execute()
            .path("books[0].title").entity(String).isEqualTo("Excession")
    }

    @Serdeable
    static record BookSummary(String title, int pages) { }
}
// end::clazz[]
