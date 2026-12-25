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

import graphql.execution.ExecutionContext;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironmentImpl;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.propagation.PropagatedContext;
import org.dataloader.DataLoader;
import org.dataloader.DataLoaderRegistry;
import org.dataloader.DelegatingDataLoader;
import org.dataloader.DispatchResult;
import org.dataloader.instrumentation.DataLoaderInstrumentation;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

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
    /**
     * The registries of the events of a subscription that are being executed.
     */
    private final Map<ExecutionContext, DataLoaderRegistry> events = new ConcurrentHashMap<>();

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
     * Gives an event of a subscription a registry of its own, so that it loads afresh, and no
     * other event gets what it loads. The loaders of the operation, which a registrar or a data
     * fetcher may still use, only lose their caches.
     *
     * @param event the execution context of the event
     */
    void beginEvent(ExecutionContext event) {
        clearCaches();
        // a registry that the application put in the place of this one does not dispatch those of the events
        if (event.getDataLoaderRegistry() == this) {
            events.put(event, new EventDataLoaders());
        }
    }

    /**
     * Dispatches what the data fetchers of an event loaded without waiting for it.
     *
     * @param event the execution context of an event that is complete
     */
    void endEvent(ExecutionContext event) {
        DataLoaderRegistry loaders = events.remove(event);
        if (loaders != null) {
            loaders.dispatchAll();
        }
    }

    /**
     * @param dataFetcher the data fetcher of a field
     * @param event       the execution context of the event that the field is part of
     * @return a data fetcher that sees the registry of the event
     */
    DataFetcher<?> inEvent(DataFetcher<?> dataFetcher, ExecutionContext event) {
        DataLoaderRegistry loaders = events.get(event);
        // an environment of an instrumentation's own cannot be copied, and keeps the loaders of the operation
        return loaders == null ? dataFetcher : environment -> dataFetcher.get(environment instanceof DataFetchingEnvironmentImpl
                ? DataFetchingEnvironmentImpl.newDataFetchingEnvironment(environment).dataLoaderRegistry(loaders).build()
                : environment);
    }

    /**
     * @return the loaders to dispatch, which are also those of the events: GraphQL Java dispatches
     * the registry of the operation only
     */
    @Override
    public List<DataLoader<?, ?>> getDataLoaders() {
        Set<DataLoader<?, ?>> loaders = new LinkedHashSet<>(super.getDataLoaders());
        events.values().forEach(event -> loaders.addAll(event.getDataLoaders()));
        return new ArrayList<>(loaders);
    }

    /**
     * Empties the caches of the loaders of the registrars, so that what is loaded from now on is
     * loaded afresh. So it is while keys are yet to be dispatched, as they can be when the events
     * of a subscription overlap: a key loaded again is then twice in its batch, which is better
     * than a later event getting an earlier value. A
     * {@code CacheMap} that a registrar chose, which may be shared, is left as it is, as is a
     * {@link org.dataloader.ValueCache}, unlike by {@link DataLoader#clearAll()}.
     */
    private void clearCaches() {
        for (DataLoader<?, ?> loader : registrarLoaders) {
            if (loader.getOptions().cacheMap().isEmpty()) {
                loader.getCacheMap().clear();
            }
        }
    }

    /**
     * The registry of an event, with copies of the loaders of the registrars, which have the same
     * batch functions and options but empty caches. A loader with a {@code CacheMap} that the
     * registrar chose, a {@link DelegatingDataLoader} of a registrar and any other loader are
     * those of the operation.
     */
    private final class EventDataLoaders extends DataLoaderRegistry {

        EventDataLoaders() {
            super(new HashMap<>(), RegistrarDataLoaders.this.instrumentation);
            // not registered, which would add the instrumentation to them again
            RegistrarDataLoaders.this.dataLoaders.forEach((name, loader) -> dataLoaders.put(name,
                    loader instanceof ContextDataLoader && loader.getOptions().cacheMap().isEmpty()
                            ? new ContextDataLoader<>(loader.transform(builder -> { }))
                            : loader));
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
