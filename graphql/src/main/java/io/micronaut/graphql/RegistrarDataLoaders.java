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

import io.micronaut.core.annotation.Internal;
import org.dataloader.CacheMap;
import org.dataloader.DataLoader;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * What an operation knows of the data loaders that the {@link DataLoaderRegistrar} beans
 * registered for it, kept in its {@link graphql.GraphQLContext}.
 *
 * @since 6.0.0
 */
@Internal
final class RegistrarDataLoaders {

    static final String KEY = RegistrarDataLoaders.class.getName();

    private final List<CacheMap<Object, ?>> caches = new ArrayList<>();

    /**
     * @param loaders the data loaders of the registrars
     */
    @SuppressWarnings("unchecked")
    RegistrarDataLoaders(Collection<DataLoader<?, ?>> loaders) {
        for (DataLoader<?, ?> loader : loaders) {
            // a cache that the registrar chose may be shared with other operations
            if (loader.getOptions().cacheMap().isEmpty()) {
                caches.add((CacheMap<Object, ?>) loader.getCacheMap());
            }
        }
    }

    /**
     * Empties the caches of the loaders, so that what is loaded from now on is loaded afresh.
     * A {@link org.dataloader.ValueCache}, which may outlive the operation, is left as it is,
     * unlike by {@link DataLoader#clearAll()}.
     */
    void clearCaches() {
        caches.forEach(CacheMap::clear);
    }
}
