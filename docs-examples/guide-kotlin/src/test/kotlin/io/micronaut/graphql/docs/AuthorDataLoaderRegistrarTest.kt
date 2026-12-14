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
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.dataloader.DataLoaderRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@MicronautTest
@Property(name = "spec.name", value = "AuthorDataLoaderRegistrarTest")
class AuthorDataLoaderRegistrarTest {

    @Inject
    lateinit var registrar: AuthorDataLoaderRegistrar

    @Test
    fun loadsAuthorsFromRegistrar() {
        val registry = DataLoaderRegistry()
        registrar.registerDataLoaders(registry, GraphQLRequest.builder("{}").build())
        val loader = registry.getDataLoader<String, Author>("authorById")!!
        val future = loader.load("banks")
        registry.dispatchAllWithCount()
        assertEquals("Iain M. Banks", future.join().name)
    }
}
