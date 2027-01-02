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

import io.micronaut.context.annotation.Property
import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import spock.lang.Specification

@MicronautTest
@Property(name = "spec.name", value = "BookErrorsTest")
class BookErrorsTest extends Specification {

    @Inject
    GraphQLTester tester

    void "a method takes the environment of the field that failed"() {
        expect:
        tester.document('mutation { updateBook(id: "9", patch: {pages: 1}) { title } }')
            .execute()
            .errors()
            .expect { it.message() == "No book 9" && it.path() == ["updateBook"] && it.classification() == "DataFetchingException" }
            .verify()
    }

    void "a method returns several errors"() {
        expect:
        tester.document("{ invalidBook { title } }")
            .execute()
            .errors()
            .satisfy { errors ->
                assert errors*.message() == ["The title is blank", "The pages are negative"]
                errors.each { error ->
                    assert error.path() == ["invalidBook"]
                    assert error.locations().size() == 1
                }
            }
    }
}
