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
import io.micronaut.context.annotation.Property
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import spock.lang.Specification

@MicronautTest
@Property(name = "graphql.execution.errors.show-messages-for", value = "java.lang.IllegalArgumentException") // the tests see why a mutation is rejected
class LibraryApiTest extends Specification {

    @Inject
    GraphQLTester tester

    void "the annotated methods resolve the schema"() {
        expect:
        tester.document('{ book(id: "1") { title author { name } } }')
            .execute()
            .path("book.author.name").entity(String).isEqualTo("Iain M. Banks")

        tester.document('mutation { addBook(input: {title: "Provenance", pages: 447, authorId: "leckie"}) { id author { name } } }')
            .execute()
            .path("addBook.author.name").entity(String).isEqualTo("Ann Leckie")
    }

    void "a book of an unknown author is rejected"() {
        expect:
        tester.document('mutation { addBook(input: {title: "Dune", pages: 412, authorId: "herbert"}) { id } }')
            .execute()
            .errors().expect { it.message().contains("No author has the id herbert") }
            .verify()

        tester.document("{ books { author { name } } }")
            .execute()
            .path("books[0].author.name").entity(String).isEqualTo("Iain M. Banks")
    }

    void "a negative limit is rejected"() {
        expect:
        tester.document('{ books(first: -1) { title } }')
            .execute()
            .errors().expect { it.message().contains("first cannot be negative") }
            .verify()
    }

    void "an explicit null is rejected"() {
        expect:
        tester.document('mutation { updateBook(id: "1", patch: {pages: null}) { pages } }')
            .execute()
            .errors().expect { it.message().contains("cannot be null") }
            .verify()

        tester.document('{ book(id: "1") { pages } }')
            .execute()
            .path("book.pages").entity(Integer).isEqualTo(451)
    }

    void "an omitted input field keeps the current value"() {
        when:
        def response = tester.document('mutation { updateBook(id: "2", patch: {pages: 400}) { title pages } }')
            .execute()

        then:
        response.path("updateBook.title").entity(String).isEqualTo("Ancillary Justice")
        response.path("updateBook.pages").entity(Integer).isEqualTo(400)
    }
}
