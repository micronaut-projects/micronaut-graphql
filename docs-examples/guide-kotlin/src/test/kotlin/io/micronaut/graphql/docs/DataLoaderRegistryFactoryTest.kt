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
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import jakarta.inject.Provider
import org.dataloader.registries.ScheduledDataLoaderRegistry
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Test

@MicronautTest
@Property(name = "spec.name", value = "DataLoaderRegistryFactoryTest")
class DataLoaderRegistryFactoryTest {

    @Inject
    lateinit var tester: GraphQLTester

    @Inject
    lateinit var registries: Provider<ScheduledDataLoaderRegistry>

    @Test
    fun eachOperationHasARegistryOfItsOwn() {
        assertNotSame(registries.get(), registries.get())

        tester.document("{ books { title author { name } } }")
            .execute()
            .path("books[0].author.name").entity(String::class.java).isEqualTo("Iain M. Banks")
    }
}
