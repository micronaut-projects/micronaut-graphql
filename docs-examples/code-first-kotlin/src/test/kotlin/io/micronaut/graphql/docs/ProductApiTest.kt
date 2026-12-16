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
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@MicronautTest
class ProductApiTest {

    @Inject
    lateinit var tester: GraphQLTester

    @Test
    fun theDirectivesAreDefinedAndApplied() {
        val sdl = javaClass.classLoader.getResourceAsStream("META-INF/micronaut/graphql/generated/codeFirst/schema.graphqls")!!
            .use { it.readAllBytes().toString(Charsets.UTF_8) }
        assertTrue(sdl.contains("directive @key(fields: String!) repeatable on OBJECT | INTERFACE"), sdl)
        assertTrue(sdl.contains("type Product @key(fields: \"id\") {\n  id: ID!\n  name: String!\n}"), sdl)
    }

    @Test
    fun theProductIsQueried() {
        tester.document("{ product(id: \"1\") { name } }")
            .execute()
            .path("product.name").entity(String::class.java).isEqualTo("Kettle")
    }
}
