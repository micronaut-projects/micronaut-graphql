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

import io.micronaut.context.annotation.Property;
import io.micronaut.graphql.test.GraphQLTester;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.List;

@MicronautTest
@Property(name = "spec.name", value = "BookNotFoundHandlerTest")
class BookNotFoundHandlerTest {

    @Inject
    GraphQLTester tester;

    @Test
    void theHandlerReportsTheErrorWithThePathOfTheField() {
        tester.document("mutation { updateBook(id: \"9\", patch: {pages: 1}) { title } }")
            .execute()
            .errors()
            .expect(error -> error.message().equals("No such book: 9")
                    && List.of("updateBook").equals(error.path())
                    && !error.locations().isEmpty()
                    && "DataFetchingException".equals(error.classification()))
            .verify();
    }
}
