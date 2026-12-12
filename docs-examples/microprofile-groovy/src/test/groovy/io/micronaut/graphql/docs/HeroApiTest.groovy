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
class HeroApiTest extends Specification {

    @Inject
    GraphQLTester tester

    void "the MicroProfile annotations resolve the schema"() {
        expect:
        tester.document("{ allHeroes { name team { name } } }")
            .execute()
            .path("allHeroes[1].team.name").entity(String).isEqualTo("X-Men")

        tester.document('{ superhero(name: "Iron Man") { name } }')
            .execute()
            .path("superhero.name").entity(String).isEqualTo("Iron Man")

        tester.document("{ greet }")
            .execute()
            .path("greet").entity(String).isEqualTo("Hello, heroes")
    }
}
