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
package io.micronaut.graphql;

import org.dataloader.DataLoaderRegistry;

import java.util.Set;

/**
 * Adds data loaders to the registry of each request.
 *
 * <p>Every bean of this type is called once per request, before execution, with a registry of
 * the request's own. A data loader caches the values it loads, so a loader registered here is
 * never shared between requests.</p>
 *
 * @since 6.0.0
 */
@FunctionalInterface
public interface DataLoaderRegistrar {

    /**
     * Registers the data loaders of a request.
     *
     * @param registry the request's registry
     * @param request  the request
     */
    void registerDataLoaders(DataLoaderRegistry registry, GraphQLRequest request);

    /**
     * Returns the names of the data loaders that this registrar registers, when known statically.
     * When every {@code DataLoaderRegistrar} bean declares its names, Micronaut GraphQL verifies
     * at startup that every resolver {@code DataLoader} parameter refers to a registered loader.
     *
     * @return the registered data loader names, or an empty set if determined dynamically per request
     * @since 6.0.0
     */
    default Set<String> getDataLoaderNames() {
        return Set.of();
    }
}
