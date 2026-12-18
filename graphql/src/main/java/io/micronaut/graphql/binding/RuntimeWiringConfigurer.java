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

import graphql.schema.idl.RuntimeWiring;
import io.micronaut.core.order.Ordered;

/**
 * Adds to the runtime wiring of the schema built from {@code @GraphQLApi} beans: custom scalars,
 * directives, type resolvers or data fetchers of fields that no annotated method resolves.
 *
 * <p>Configurers run in order after the annotated methods are wired, so a data fetcher or type
 * resolver they register replaces the one an annotated method or the default would give.</p>
 *
 * @since 6.0.0
 */
@FunctionalInterface
public interface RuntimeWiringConfigurer extends Ordered {

    /**
     * Configures the runtime wiring.
     *
     * @param builder the runtime wiring builder
     */
    void configure(RuntimeWiring.Builder builder);
}
