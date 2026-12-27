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

import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;
import io.micronaut.context.annotation.Requires;
import io.micronaut.graphql.binding.TypeDefinitionRegistryConfigurer;
import jakarta.inject.Singleton;

/**
 * Makes a schema that cannot be built, for the test of {@link SchemaCheck}.
 */
@Singleton
@Requires(property = "spec.unregistered-scalar")
public class UnregisteredScalar implements TypeDefinitionRegistryConfigurer {

    @Override
    public void configure(TypeDefinitionRegistry registry) {
        registry.merge(new SchemaParser().parse("scalar Isbn"));
    }
}
