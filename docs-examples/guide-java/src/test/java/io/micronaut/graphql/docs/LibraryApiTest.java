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
import io.micronaut.context.annotation.Property;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

@MicronautTest
@Property(name = "graphql.execution.errors.show-messages-for", value = "java.lang.IllegalArgumentException") // the tests see why a mutation is rejected
class LibraryApiTest {

    @Inject
    GraphQLTester tester;

    @Test
    void resolvesTheSchemaWithTheAnnotatedMethods() {
        tester.document("{ book(id: \"1\") { title author { name } } }")
            .execute()
            .path("book.author.name").entity(String.class).isEqualTo("Iain M. Banks");

        tester.document("mutation { addBook(input: {title: \"Provenance\", pages: 447, authorId: \"leckie\"}) { id author { name } } }")
            .execute()
            .path("addBook.author.name").entity(String.class).isEqualTo("Ann Leckie");
    }

    @Test
    void aBookOfAnUnknownAuthorIsRejected() {
        tester.document("mutation { addBook(input: {title: \"Dune\", pages: 412, authorId: \"herbert\"}) { id } }")
            .execute()
            .errors().expect(error -> error.message().contains("No author has the id herbert"))
            .verify();

        tester.document("{ books { author { name } } }")
            .execute()
            .path("books[0].author.name").entity(String.class).isEqualTo("Iain M. Banks");
    }

    @Test
    void aNegativeLimitIsRejected() {
        tester.document("{ books(first: -1) { title } }")
            .execute()
            .errors().expect(error -> error.message().contains("first cannot be negative"))
            .verify();
    }

    @Test
    void anExplicitNullIsRejected() {
        tester.document("mutation { updateBook(id: \"1\", patch: {pages: null}) { pages } }")
            .execute()
            .errors().expect(error -> error.message().contains("cannot be null"))
            .verify();

        tester.document("{ book(id: \"1\") { pages } }")
            .execute()
            .path("book.pages").entity(Integer.class).isEqualTo(451);
    }

    @Test
    void anOmittedInputFieldKeepsTheCurrentValue() {
        GraphQLTester.Response response = tester.document("mutation { updateBook(id: \"2\", patch: {pages: 400}) { title pages } }")
            .execute();
        response.path("updateBook.title").entity(String.class).isEqualTo("Ancillary Justice");
        response.path("updateBook.pages").entity(Integer.class).isEqualTo(400);
    }
}
