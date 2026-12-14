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
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import org.dataloader.DataLoaderRegistry
import spock.lang.Specification

@MicronautTest
@Property(name = "spec.name", value = "AuthorDataLoaderRegistrarTest")
class AuthorDataLoaderRegistrarTest extends Specification {

    @Inject
    AuthorDataLoaderRegistrar registrar

    void "loads authors from registrar"() {
        given:
        def registry = new DataLoaderRegistry()
        registrar.registerDataLoaders(registry, GraphQLRequest.builder("{}").build())
        def loader = registry.<String, Author>getDataLoader("authorById")

        when:
        def future = loader.load("banks")
        registry.dispatchAllWithCount()

        then:
        future.join().name() == "Iain M. Banks"
    }
}
