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
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import spock.lang.Specification

@MicronautTest
class CatalogApiTest extends Specification {

    @Inject
    GraphQLTester tester

    void "the schema is generated from the methods"() {
        when:
        String sdl = getClass().classLoader.getResourceAsStream("META-INF/micronaut/graphql/generated/codeFirst/schema.graphqls").withCloseable { it.text }

        then:
        sdl.contains("book(id: ID!): Book")
        sdl.contains("bookPage(first: Int, after: String): BookConnection!")
        sdl.contains('recentBooks(limit: Int! = 2): [Book!]! @deprecated(reason: "Use books instead")')
        sdl.contains('"A published book"\ntype Book {')
    }

    void "the methods resolve the schema"() {
        expect:
        tester.document("{ books(genre: SCIENCE_FICTION) { title summary label } }")
            .execute()
            .path("books[1].summary").entity(String).isEqualTo("Ancillary Justice (300000 sold)")

        tester.document("{ recentBooks { title } }")
            .execute()
            .path("recentBooks").entityList(Object).hasSize(2)

        tester.document("{ recentBooks(limit: -1) { title } }")
            .execute()
            .errors()
            .satisfy { errors -> assert errors.size() == 1 }

        tester.document("{ bookPage(first: 1) { edges { node { title } cursor } pageInfo { hasNextPage endCursor } } }")
            .execute()
            .path("bookPage.edges[0].node.title").entity(String).isEqualTo("Excession")

        tester.document('mutation { addBook(input: {title: "Provenance", genre: SCIENCE_FICTION}) { id genre } }')
            .execute()
            .path("addBook.genre").entity(String).isEqualTo("SCIENCE_FICTION")
    }

    void "a batched field resolves the books of a selection at once"() {
        expect:
        tester.document("{ books { title salesRank } }")
            .execute()
            .path("books[1].salesRank").entity(Integer).isEqualTo(1)
    }

    void "the documentation comments describe the schema"() {
        when:
        String sdl = getClass().classLoader.getResourceAsStream("META-INF/micronaut/graphql/generated/codeFirst/schema.graphqls").withCloseable { it.text }

        then:
        sdl.contains('"""\nA published novel.\n\nNovels are immutable.\n"""\ntype Novel {\n  "the title, such as `\\"Dune\\"`"\n  title: String!\n}')
        tester.document("{ novels { title } }")
            .execute()
            .path("novels[0].title").entity(String).isEqualTo("Dune")
    }
}
