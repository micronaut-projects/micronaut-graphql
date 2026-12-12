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

import static org.junit.jupiter.api.Assertions.assertEquals;

@MicronautTest
class ErrorsTest {

    @Inject
    GraphQLTester tester;

    @Test
    void errors() {
        // tag::errors[]
        tester.document("{ books { title } partial }")
            .execute()
            .errors()
            .expect(error -> error.message().equals("partial failed")) // <1>
            .filter(error -> "DataFetchingException".equals(error.classification())) // <2>
            .path("books").hasValue();

        tester.document("{ nope }")
            .execute()
            .errors()
            .satisfy(errors -> assertEquals("ValidationError", errors.get(0).classification())); // <3>

        tester.document("{ books { title } }").executeAndVerify(); // <4>
        // end::errors[]
    }

    @Test
    void resolvedError() {
        tester.document("mutation { updateBook(id: \"9\", patch: {pages: 1}) { title } }")
            .execute()
            .errors()
            .expect(error -> error.message().equals("No such book"))
            .verify();
    }
}
