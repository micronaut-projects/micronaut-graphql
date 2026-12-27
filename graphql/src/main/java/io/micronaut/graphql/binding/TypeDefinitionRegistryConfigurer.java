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
package io.micronaut.graphql.binding;

import graphql.schema.idl.TypeDefinitionRegistry;
import io.micronaut.core.order.Ordered;

/**
 * Contributes to or transforms the {@link TypeDefinitionRegistry} before the schema built from
 * {@code @GraphQLApi} beans is wired.
 *
 * @since 6.0.0
 */
@FunctionalInterface
public interface TypeDefinitionRegistryConfigurer extends Ordered {

    /**
     * Configures the type definition registry.
     *
     * @param registry the type definition registry
     */
    void configure(TypeDefinitionRegistry registry);
}
