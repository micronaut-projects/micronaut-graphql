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
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.DataFetchingEnvironmentImpl;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.propagation.PropagatedContext;
import org.dataloader.DataLoader;
import org.dataloader.DataLoaderOptions;
import org.dataloader.DataLoaderRegistry;
import org.dataloader.DelegatingDataLoader;
import org.dataloader.DispatchResult;
import org.dataloader.instrumentation.DataLoaderInstrumentation;
import org.dataloader.stats.Statistics;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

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
     * The event of a subscription that uses the loaders of this registry themselves.
     */
    private final AtomicReference<@Nullable ExecutionContext> owner = new AtomicReference<>();
    /**
     * The events that began while another one was being executed, with the loaders of each.
     */
    private final Map<ExecutionContext, EventDataLoaders> overlapping = new ConcurrentHashMap<>();
    /**
     * What the loaders of the overlapping events that have ended counted.
     */
    private final AtomicReference<Statistics> ended = new AtomicReference<>(new Statistics());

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
     * Makes an event of a subscription load afresh. An event that begins while another one is
     * being executed gets loaders of its own, since the earlier one can still cache a value in
     * those that it uses.
     *
     * @param event the execution context of the event
     */
    void beginEvent(ExecutionContext event) {
        // only this registry dispatches the loaders of an event, not one that the application put in its place
        if (!owner.compareAndSet(null, event) && event.getDataLoaderRegistry() == this) {
            overlapping.put(event, new EventDataLoaders());
        }
        // not before, or an event that ends meanwhile could leave a value in the loaders this one takes over
        clearCaches();
    }

    /**
     * @param event the execution context of an event that is complete
     */
    void endEvent(ExecutionContext event) {
        if (!owner.compareAndSet(event, null)) {
            EventDataLoaders loaders = overlapping.remove(event);
            if (loaders != null) {
                ended.accumulateAndGet(loaders.ownStatistics(), Statistics::combine);
            }
        }
    }

    /**
     * @param event the execution context of an event
     * @return the loaders of the event, or {@code null} if it uses those of this registry
     */
    @Nullable EventDataLoaders eventLoaders(ExecutionContext event) {
        return overlapping.get(event);
    }

    /**
     * @return the loaders to dispatch, which include those of the overlapping events
     */
    @Override
    public List<DataLoader<?, ?>> getDataLoaders() {
        List<DataLoader<?, ?>> loaders = super.getDataLoaders();
        overlapping.values().forEach(event -> loaders.addAll(event.own.values()));
        return loaders;
    }

    @Override
    public Statistics getStatistics() {
        Statistics statistics = super.getStatistics().combine(ended.get());
        for (EventDataLoaders event : overlapping.values()) {
            statistics = statistics.combine(event.ownStatistics());
        }
        return statistics;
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
     * The registry that the data fetchers of an overlapping event see. A loader of a registrar
     * is copied when the event first looks it up, with its batch function and options but an
     * empty cache. A loader that does not cache, one with a {@code CacheMap} that the registrar
     * chose, a {@link DelegatingDataLoader} of a registrar and every other loader are those of
     * the operation, where a loader that is registered goes too.
     */
    final class EventDataLoaders extends DataLoaderRegistry {

        private final Map<String, DataLoader<?, ?>> own = new ConcurrentHashMap<>();

        /**
         * @param environment the environment of a field of the event
         * @return the environment, with the loaders of the event
         */
        DataFetchingEnvironment environment(DataFetchingEnvironment environment) {
            // an environment of an instrumentation's own cannot be copied, and keeps the loaders of the operation
            return environment instanceof DataFetchingEnvironmentImpl
                    ? DataFetchingEnvironmentImpl.newDataFetchingEnvironment(environment).dataLoaderRegistry(this).build()
                    : environment;
        }

        private Statistics ownStatistics() {
            Statistics statistics = new Statistics();
            for (DataLoader<?, ?> loader : own.values()) {
                statistics = statistics.combine(loader.getStatistics());
            }
            return statistics;
        }

        @SuppressWarnings("unchecked")
        private <K, V> DataLoader<K, V> own(String name, DataLoader<K, V> loader) {
            if (!(loader instanceof ContextDataLoader<K, V> shared) || !registrarLoaders.contains(loader)) {
                return loader;
            }
            DataLoaderOptions options = loader.getOptions();
            if (!options.cachingEnabled() || options.cacheMap().isPresent()) {
                return loader;
            }
            return (DataLoader<K, V>) own.computeIfAbsent(name, key -> new ContextDataLoader<>(shared.transform(builder -> { })));
        }

        @Override
        public <K, V> @Nullable DataLoader<K, V> getDataLoader(String key) {
            DataLoader<K, V> loader = RegistrarDataLoaders.this.getDataLoader(key);
            return loader == null ? null : own(key, loader);
        }

        @Override
        public <K, V> DataLoader<K, V> computeIfAbsent(String key, Function<String, DataLoader<?, ?>> mappingFunction) {
            return own(key, RegistrarDataLoaders.this.computeIfAbsent(key, mappingFunction));
        }

        @Override
        public DataLoaderRegistry register(DataLoader<?, ?> dataLoader) {
            RegistrarDataLoaders.this.register(dataLoader);
            return this;
        }

        @Override
        public DataLoaderRegistry register(String key, DataLoader<?, ?> dataLoader) {
            RegistrarDataLoaders.this.register(key, dataLoader);
            return this;
        }

        @Override
        public <K, V> DataLoader<K, V> registerAndGet(String key, DataLoader<?, ?> dataLoader) {
            return RegistrarDataLoaders.this.registerAndGet(key, dataLoader);
        }

        @Override
        public DataLoaderRegistry unregister(String key) {
            RegistrarDataLoaders.this.unregister(key);
            return this;
        }

        @Override
        public DataLoaderRegistry combine(DataLoaderRegistry registry) {
            DataLoaderRegistry combined = new DataLoaderRegistry();
            getDataLoadersMap().forEach(combined::register);
            registry.getDataLoadersMap().forEach(combined::register);
            return combined;
        }

        @Override
        public Map<String, DataLoader<?, ?>> getDataLoadersMap() {
            Map<String, DataLoader<?, ?>> loaders = RegistrarDataLoaders.this.getDataLoadersMap();
            loaders.replaceAll(this::own);
            return loaders;
        }

        @Override
        public List<DataLoader<?, ?>> getDataLoaders() {
            return List.copyOf(getDataLoadersMap().values());
        }

        @Override
        public Set<String> getKeys() {
            return RegistrarDataLoaders.this.getKeys();
        }

        @Override
        public void dispatchAll() {
            RegistrarDataLoaders.this.dispatchAll();
        }

        @Override
        public int dispatchAllWithCount() {
            return RegistrarDataLoaders.this.dispatchAllWithCount();
        }

        @Override
        public int dispatchDepth() {
            return RegistrarDataLoaders.this.dispatchDepth();
        }

        @Override
        public Statistics getStatistics() {
            return RegistrarDataLoaders.this.getStatistics();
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
