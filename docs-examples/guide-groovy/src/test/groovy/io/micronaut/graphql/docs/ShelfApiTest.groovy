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
class ShelfApiTest extends Specification {

    @Inject
    GraphQLTester tester

    void "the contract binds the methods of its implementation"() {
        expect:
        tester.document("{ shelf(first: 1) { label(upper: true) } }")
            .execute()
            .path("shelf[0].label").entity(String).isEqualTo("PROVENANCE")
    }

    void "the argument has the name that the contract gives it"() {
        expect:
        tester.document("{ shelf(first: 0) { title } }")
            .execute()
            .path("shelf").entityList(String).hasSize(0)
    }
}
