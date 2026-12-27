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
class ShelfApiTest {

    @Inject
    lateinit var tester: GraphQLTester

    @Test
    fun theContractBindsTheMethodsOfItsImplementation() {
        tester.document("{ shelf(first: 1) { label(upper: true) } }")
            .execute()
            .path("shelf[0].label").entity(String::class.java).isEqualTo("PROVENANCE")
    }

    @Test
    fun theArgumentHasTheNameThatTheContractGivesIt() {
        tester.document("{ shelf(first: 0) { title } }")
            .execute()
            .path("shelf").entityList(String::class.java).hasSize(0)
    }
}
