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
import org.dataloader.BatchLoader;
import org.dataloader.BatchLoaderWithContext;
import org.dataloader.BatchPublisher;
import org.dataloader.BatchPublisherWithContext;
import org.dataloader.CacheMap;
import org.dataloader.DataLoader;
import org.dataloader.MappedBatchLoader;
import org.dataloader.MappedBatchLoaderWithContext;
import org.dataloader.MappedBatchPublisher;
import org.dataloader.MappedBatchPublisherWithContext;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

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
    private volatile @Nullable PropagatedContext context;

    /**
     * A copy of a data loader of a registrar whose batch function runs in the context of the
     * operation, as a resolver method does: the thread that dispatches a batch is the one that
     * completed the last value of a level, which may run outside the request.
     *
     * @param loader the data loader
     * @return the data loader of the operation, which has the future cache of the given one
     */
    @SuppressWarnings("unchecked")
    DataLoader<?, ?> adopt(DataLoader<?, ?> loader) {
        CacheMap<Object, ?> cache = (CacheMap<Object, ?>) loader.getCacheMap();
        // a cache that the registrar chose may be shared with other operations
        if (loader.getOptions().cacheMap().isEmpty()) {
            caches.add(cache);
        }
        // the copy keeps the cache, so that what the registrar primed stays
        return loader.transform(builder -> builder
                .options(loader.getOptions().transform(options -> options.setCacheMap(cache)))
                .batchLoadFunction(inOperationContext(loader.getBatchLoadFunction())));
    }

    /**
     * @param context the propagated context of the operation, once it starts
     */
    void start(@Nullable PropagatedContext context) {
        this.context = context;
    }

    /**
     * @param function a batch function, of any of the kinds that {@link org.dataloader.DataLoaderFactory}
     *                 takes
     * @return a function of the same kind, which calls it in the context of the operation
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private Object inOperationContext(Object function) {
        // in the order in which a data loader picks the kind of a function that is of more than one
        return switch (function) {
            case MappedBatchLoaderWithContext loader -> (MappedBatchLoaderWithContext) (keys, environment) ->
                    call(() -> loader.load(keys, environment));
            case MappedBatchLoader loader -> (MappedBatchLoader) keys -> call(() -> loader.load(keys));
            case BatchPublisherWithContext loader -> (BatchPublisherWithContext) (keys, subscriber, environment) ->
                    run(() -> loader.load(keys, subscriber, environment));
            case BatchPublisher loader -> (BatchPublisher) (keys, subscriber) -> run(() -> loader.load(keys, subscriber));
            case MappedBatchPublisherWithContext loader -> (MappedBatchPublisherWithContext) (keys, subscriber, environment) ->
                    run(() -> loader.load(keys, subscriber, environment));
            case MappedBatchPublisher loader -> (MappedBatchPublisher) (keys, subscriber) ->
                    run(() -> loader.load(keys, subscriber));
            case BatchLoaderWithContext loader -> (BatchLoaderWithContext) (keys, environment) ->
                    call(() -> loader.load(keys, environment));
            case BatchLoader loader -> (BatchLoader) keys -> call(() -> loader.load(keys));
            default -> function;
        };
    }

    private <T> T call(Supplier<T> batch) {
        return OperationPropagatedContext.callBatch(context, batch);
    }

    private void run(Runnable batch) {
        call(() -> {
            batch.run();
            return Boolean.TRUE;
        });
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
