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
class ProductApiTest extends Specification {

    @Inject
    GraphQLTester tester

    void "the directives are defined and applied"() {
        when:
        String sdl = getClass().classLoader.getResourceAsStream("META-INF/micronaut/graphql/generated/codeFirst/schema.graphqls").withCloseable { it.text }

        then:
        sdl.contains("directive @key(fields: String!) repeatable on OBJECT | INTERFACE")
        sdl.contains('type Product @key(fields: "id") {\n  id: ID!\n  name: String!\n}')
    }

    void "the product is queried"() {
        expect:
        tester.document('{ product(id: "1") { name } }')
            .execute()
            .path("product.name").entity(String).isEqualTo("Kettle")
    }
}
