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
package io.micronaut.graphql.micrometer;

import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micronaut.core.annotation.Internal;
import jakarta.inject.Singleton;
import org.dataloader.BatchLoaderEnvironment;
import org.dataloader.DataLoader;
import org.dataloader.instrumentation.DataLoaderInstrumentation;
import org.dataloader.instrumentation.DataLoaderInstrumentationContext;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Records the {@value GraphQLMetrics#DATA_LOADER} timer and the
 * {@value GraphQLMetrics#DATA_LOADER_BATCH_SIZE} summary of each batch a data loader loads.
 *
 * @since 6.0.0
 */
@Internal
@Singleton
final class GraphQLDataLoaderMetrics implements DataLoaderInstrumentation {

    private final MeterRegistry registry;
    private final Meter.MeterProvider<Timer> batches;
    private final Meter.MeterProvider<DistributionSummary> batchSizes;

    GraphQLDataLoaderMetrics(MeterRegistry registry) {
        this.registry = registry;
        this.batches = Timer.builder(GraphQLMetrics.DATA_LOADER)
                .description("The time the batch loads of data loaders take")
                .withRegistry(registry);
        this.batchSizes = DistributionSummary.builder(GraphQLMetrics.DATA_LOADER_BATCH_SIZE)
                .description("The number of keys of each batch a data loader loads")
                .withRegistry(registry);
    }

    @Override
    public DataLoaderInstrumentationContext<List<?>> beginBatchLoader(DataLoader<?, ?> dataLoader, List<?> keys,
                                                                      BatchLoaderEnvironment environment) {
        String name = dataLoader.getName() == null || dataLoader.getName().isEmpty() ? GraphQLMetrics.UNKNOWN_LOADER : dataLoader.getName();
        batchSizes.withTag(GraphQLMetrics.LOADER_TAG, name).record(keys.size());
        long start = registry.config().clock().monotonicTime();
        return new DataLoaderInstrumentationContext<>() {
            @Override
            public void onCompleted(@Nullable List<?> result, @Nullable Throwable error) {
                batches.withTags(
                                GraphQLMetrics.LOADER_TAG, name,
                                GraphQLMetrics.OUTCOME_TAG, error == null ? GraphQLMetrics.SUCCESS : GraphQLMetrics.ERROR,
                                GraphQLMetrics.ERROR_TYPE_TAG, error == null ? GraphQLMetrics.NONE : GraphQLMetricsInstrumentation.errorType(error))
                        .record(registry.config().clock().monotonicTime() - start, TimeUnit.NANOSECONDS);
            }
        };
    }
}
