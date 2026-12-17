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
package io.micronaut.graphql.docs;

import io.micronaut.graphql.test.GraphQLTester;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
class CatalogApiTest {

    @Inject
    GraphQLTester tester;

    @Test
    void theSchemaIsGeneratedFromTheMethods() throws IOException {
        String sdl;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("META-INF/micronaut/graphql/generated/codeFirst/schema.graphqls")) {
            sdl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertTrue(sdl.contains("book(id: ID!): Book"), sdl);
        assertTrue(sdl.contains("bookPage(first: Int, after: String): BookConnection!"), sdl);
        assertTrue(sdl.contains("recentBooks(limit: Int! = 2): [Book!]! @deprecated(reason: \"Use books instead\")"), sdl);
        assertTrue(sdl.contains("\"A published book\"\ntype Book {"), sdl);
    }

    @Test
    void theMethodsResolveTheSchema() {
        tester.document("{ books(genre: SCIENCE_FICTION) { title summary label } }")
            .execute()
            .path("books[1].summary").entity(String.class).isEqualTo("Ancillary Justice (300000 sold)");

        tester.document("{ recentBooks { title } }")
            .execute()
            .path("recentBooks").entityList(Object.class).hasSize(2);

        tester.document("{ recentBooks(limit: -1) { title } }")
            .execute()
            .errors()
            .satisfy(errors -> assertTrue(errors.size() == 1, String.valueOf(errors)));

        tester.document("{ bookPage(first: 1) { edges { node { title } cursor } pageInfo { hasNextPage endCursor } } }")
            .execute()
            .path("bookPage.edges[0].node.title").entity(String.class).isEqualTo("Excession");

        tester.document("mutation { addBook(input: {title: \"Provenance\", genre: SCIENCE_FICTION}) { id genre } }")
            .execute()
            .path("addBook.genre").entity(String.class).isEqualTo("SCIENCE_FICTION");
    }

    @Test
    void aBatchedFieldResolvesTheBooksOfASelectionAtOnce() {
        tester.document("{ books { title salesRank } }")
            .execute()
            .path("books[1].salesRank").entity(Integer.class).isEqualTo(1);
    }

    @Test
    void theDocumentationCommentsDescribeTheSchema() throws IOException {
        String sdl;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("META-INF/micronaut/graphql/generated/codeFirst/schema.graphqls")) {
            sdl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertTrue(sdl.contains("\"\"\"\nA published novel.\n\nNovels are immutable.\n\"\"\"\ntype Novel {\n  \"the title, such as `\\\"Dune\\\"`\"\n  title: String!\n}"), sdl);
        tester.document("{ novels { title } }")
            .execute()
            .path("novels[0].title").entity(String.class).isEqualTo("Dune");
    }
}
