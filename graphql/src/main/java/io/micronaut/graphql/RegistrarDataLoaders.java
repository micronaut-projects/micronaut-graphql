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
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.DataFetchingEnvironmentImpl;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.util.SupplierUtil;
import org.dataloader.DataLoader;
import org.dataloader.DataLoaderRegistry;
import org.dataloader.DelegatingDataLoader;
import org.dataloader.DispatchResult;
import org.dataloader.instrumentation.DataLoaderInstrumentation;
import org.dataloader.stats.Statistics;
import org.dataloader.stats.StatisticsCollector;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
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
final class RegistrarDataLoaders extends OperationDataLoaderRegistry {

    static final String KEY = RegistrarDataLoaders.class.getName();

    private List<DataLoader<?, ?>> registrarLoaders = List.of();
    @SuppressWarnings("java:S3077") // volatile publishes the reference, and what it refers to is safe to share
    private volatile @Nullable PropagatedContext context;
    /**
     * The registries of the events of a subscription that are being executed, or {@code null} as long as
     * there was no event, so that another operation does not pay for them.
     */
    @SuppressWarnings("java:S3077") // volatile publishes the reference, and what it refers to is safe to share
    private volatile @Nullable Map<ExecutionContext, EventDataLoaders> events;

    RegistrarDataLoaders(@Nullable DataLoaderInstrumentation instrumentation) {
        super(instrumentation);
    }

    /**
     * Takes what is registered so far to be the loaders of the registrars, and makes the
     * registry dispatch them in the context of the operation. A {@link DelegatingDataLoader} of
     * a registrar is left as it is, since it may be looked up as its own type.
     */
    void adopt() {
        if (dataLoaders.isEmpty()) {
            return;
        }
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
            events().put(event, new EventDataLoaders());
        }
    }

    private synchronized Map<ExecutionContext, EventDataLoaders> events() {
        Map<ExecutionContext, EventDataLoaders> registries = events;
        if (registries == null) {
            registries = new ConcurrentHashMap<>();
            events = registries;
        }
        return registries;
    }

    /**
     * Dispatches what the data fetchers of an event loaded without waiting for it.
     *
     * @param event the execution context of an event that is complete
     */
    void endEvent(ExecutionContext event) {
        Map<ExecutionContext, EventDataLoaders> registries = events;
        EventDataLoaders loaders = registries == null ? null : registries.remove(event);
        if (loaders != null) {
            loaders.dispatchAll();
        }
    }

    /**
     * @param parameters the parameters of a field
     * @return parameters whose environment has the registry of the event that the field is part
     * of, or the given ones if it is not part of an event with a registry of its own
     */
    static InstrumentationFieldFetchParameters inEvent(InstrumentationFieldFetchParameters parameters) {
        ExecutionContext event = parameters.getExecutionContext();
        DataLoaderRegistry loaders = registryOf(event);
        return loaders == null ? parameters : new InstrumentationFieldFetchParameters(event,
                SupplierUtil.memoized(() -> inEvent(parameters.getEnvironment(), loaders)),
                // GraphQL Java neither uses these nor has a getter for them
                null, parameters.isTrivialDataFetcher());
    }

    /**
     * @param dataFetcher the data fetcher of a field, also a trivial one, since a getter can take
     *                    the environment and load with it
     * @param event       the execution context of the event that the field is part of
     * @return a data fetcher that sees the registry of the event
     */
    @SuppressWarnings("java:S1452") // the type of the value is that of the field
    static DataFetcher<?> inEvent(DataFetcher<?> dataFetcher, ExecutionContext event) {
        DataLoaderRegistry loaders = registryOf(event);
        return loaders == null ? dataFetcher : environment -> dataFetcher.get(inEvent(environment, loaders));
    }

    private static DataFetchingEnvironment inEvent(DataFetchingEnvironment environment, DataLoaderRegistry loaders) {
        // one of another type, of an instrumentation around that of the GraphQL bean, cannot be copied
        return environment instanceof DataFetchingEnvironmentImpl
                ? DataFetchingEnvironmentImpl.newDataFetchingEnvironment(environment).dataLoaderRegistry(loaders).build()
                : environment;
    }

    private static @Nullable DataLoaderRegistry registryOf(ExecutionContext event) {
        RegistrarDataLoaders loaders = event.isSubscriptionOperation() ? event.getGraphQLContext().get(KEY) : null;
        Map<ExecutionContext, EventDataLoaders> registries = loaders == null ? null : loaders.events;
        return registries == null ? null : registries.get(event);
    }

    /**
     * @return the collector that a loader and its copies all count with, or {@code null} if each
     * gets another one
     */
    private static @Nullable StatisticsCollector sharedCollector(DataLoader<?, ?> loader) {
        StatisticsCollector collector = loader.getOptions().getStatisticsCollector();
        return collector == loader.getOptions().getStatisticsCollector() ? collector : null;
    }

    /**
     * @return the loaders to dispatch, which are also those of the events: GraphQL Java dispatches
     * the registry of the operation only
     */
    @Override
    public List<DataLoader<?, ?>> getDataLoaders() {
        Map<ExecutionContext, EventDataLoaders> registries = events;
        if (registries == null) {
            return super.getDataLoaders();
        }
        Set<DataLoader<?, ?>> loaders = new LinkedHashSet<>(super.getDataLoaders());
        registries.values().forEach(event -> loaders.addAll(event.getDataLoaders()));
        return new ArrayList<>(loaders);
    }

    /**
     * Dispatches each loader once, as GraphQL Java does for each level of an operation. The context of
     * the operation is entered once for all the loaders of the registrars, most of which have nothing to load.
     */
    @Override
    public void dispatchAll() {
        if (registrarLoaders.isEmpty()) {
            super.dispatchAll();
            return;
        }
        List<DataLoader<?, ?>> loaders = getDataLoaders();
        OperationPropagatedContext.<@Nullable Void>call(context, () -> {
            for (DataLoader<?, ?> loader : loaders) {
                if (loader instanceof ContextDataLoader<?, ?> registrarLoader && registrarLoader.isOf(this)) {
                    registrarLoader.getDelegate().dispatch();
                }
            }
            return null;
        });
        for (DataLoader<?, ?> loader : loaders) {
            if (!(loader instanceof ContextDataLoader<?, ?> registrarLoader && registrarLoader.isOf(this))) {
                loader.dispatch();
            }
        }
    }

    /**
     * Empties the caches of the loaders of the registrars, also while keys are yet to be
     * dispatched. A {@code CacheMap} that a registrar chose is left as it is, as is a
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
    private final class EventDataLoaders extends OperationDataLoaderRegistry {

        EventDataLoaders() {
            super(RegistrarDataLoaders.this.instrumentation);
            // not registered, which would add the instrumentation to them again
            RegistrarDataLoaders.this.dataLoaders.forEach((name, loader) -> dataLoaders.put(name,
                    loader instanceof ContextDataLoader<?, ?> registrarLoader && loader.getOptions().cacheMap().isEmpty()
                            ? registrarLoader.forEvent()
                            : loader));
        }
    }

    /**
     * Calls the batch function of a data loader in the context of the operation, as a resolver
     * method runs: the thread that dispatches a batch is the one that completed the last value of
     * a level, which may run outside the request. In the registry of the operation it wraps the
     * registered data loader itself, so that what was loaded or primed with that one, and whoever
     * kept a reference to it, share its keys and cache. With an instrumentation, that is the copy
     * that {@link DataLoaderRegistry#registerAndGet} returns, and not the one the registrar built.
     * In that of an event it wraps a copy, and what the copies count is part of the statistics of
     * the one of the operation.
     *
     * @param <K> the type of the keys
     * @param <V> the type of the values
     */
    private final class ContextDataLoader<K, V> extends DelegatingDataLoader<K, V> {

        /**
         * What the copies count with, once there is one, if that is not what this one counts with.
         */
        @SuppressWarnings("java:S3077") // volatile publishes the reference, and what it refers to is safe to share
        private volatile @Nullable StatisticsCollector copies;

        ContextDataLoader(DataLoader<K, V> delegate) {
            super(delegate);
        }

        /**
         * @param operation the registry of an operation
         * @return whether this is a loader of that operation: a registrar can add one of another operation
         */
        boolean isOf(RegistrarDataLoaders operation) {
            return RegistrarDataLoaders.this == operation;
        }

        /**
         * @return a copy for an event, with an empty cache
         */
        synchronized ContextDataLoader<K, V> forEvent() {
            if (copies == null && sharedCollector(this) == null) {
                copies = getOptions().getStatisticsCollector();
            }
            StatisticsCollector collector = copies;
            return new ContextDataLoader<>(transform(builder -> {
                if (collector != null) {
                    builder.options(getOptions().transform(options -> options.setStatisticsCollector(() -> collector)));
                }
            }));
        }

        @Override
        public Statistics getStatistics() {
            StatisticsCollector collector = copies;
            return collector == null ? super.getStatistics() : super.getStatistics().combine(collector.getStatistics());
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
