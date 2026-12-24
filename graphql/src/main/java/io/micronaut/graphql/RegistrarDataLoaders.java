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
import io.micronaut.core.propagation.PropagatedContext;
import org.dataloader.DataLoader;
import org.dataloader.DataLoaderRegistry;
import org.dataloader.DelegatingDataLoader;
import org.dataloader.DispatchResult;
import org.dataloader.instrumentation.DataLoaderInstrumentation;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * The data loader registry of an operation, to which the {@link DataLoaderRegistrar} beans add
 * their loaders, and which is kept in its {@link graphql.GraphQLContext}.
 *
 * @since 6.0.0
 */
@Internal
final class RegistrarDataLoaders extends DataLoaderRegistry {

    static final String KEY = RegistrarDataLoaders.class.getName();

    private List<DataLoader<?, ?>> registrarLoaders = List.of();
    private volatile @Nullable PropagatedContext context;

    RegistrarDataLoaders(@Nullable DataLoaderInstrumentation instrumentation) {
        super(new HashMap<>(), instrumentation);
    }

    /**
     * Takes what is registered so far to be the loaders of the registrars, and makes the
     * registry dispatch them in the context of the operation. A {@link DelegatingDataLoader} of
     * a registrar is left as it is, since it may be looked up as its own type.
     */
    void adopt() {
        dataLoaders.replaceAll((name, loader) -> loader instanceof DelegatingDataLoader
                ? loader
                : new ContextDataLoader<>(loader));
        registrarLoaders = List.copyOf(dataLoaders.values());
    }

    /**
     * @param context the propagated context of the operation, once it starts
     */
    void start(@Nullable PropagatedContext context) {
        this.context = context;
    }

    /**
     * Empties the caches of the loaders of the registrars, so that what is loaded from now on is
     * loaded afresh. The cache of a loader with keys that are yet to be dispatched is kept: a key
     * loaded again would be twice in its batch, when the events of a subscription overlap. A key
     * that another thread loads at this very moment can still be. A
     * {@code CacheMap} that a registrar chose, which may be shared, is left as it is, as is a
     * {@link org.dataloader.ValueCache}, unlike by {@link DataLoader#clearAll()}.
     */
    void clearCaches() {
        for (DataLoader<?, ?> loader : registrarLoaders) {
            if (loader.getOptions().cacheMap().isEmpty() && loader.dispatchDepth() == 0) {
                loader.getCacheMap().clear();
            }
        }
    }

    /**
     * Calls the batch function of a data loader in the context of the operation, as a resolver
     * method runs: the thread that dispatches a batch is the one that completed the last value of
     * a level, which may run outside the request. The data loader of the registrar stays the one
     * that holds the keys and the cache, so that what was loaded or primed with it, and whoever
     * kept a reference to it, share them.
     *
     * @param <K> the type of the keys
     * @param <V> the type of the values
     */
    private final class ContextDataLoader<K, V> extends DelegatingDataLoader<K, V> {

        ContextDataLoader(DataLoader<K, V> delegate) {
            super(delegate);
        }

        @Override
        public CompletableFuture<List<V>> dispatch() {
            return OperationPropagatedContext.call(context, super::dispatch);
        }

        @Override
        public DispatchResult<V> dispatchWithCounts() {
            return OperationPropagatedContext.call(context, super::dispatchWithCounts);
        }

        @Override
        public List<V> dispatchAndJoin() {
            return OperationPropagatedContext.call(context, super::dispatchAndJoin);
        }
    }
}
