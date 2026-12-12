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
package example.observability;

import io.micronaut.context.annotation.Requires;
import io.micronaut.runtime.http.scope.RequestScope;
import io.micronaut.scheduling.TaskExecutors;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Named;
import org.dataloader.DataLoaderFactory;
import org.dataloader.instrumentation.ChainedDataLoaderInstrumentation;
import org.dataloader.instrumentation.DataLoaderInstrumentation;
import org.dataloader.registries.ScheduledDataLoaderRegistry;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;

/**
 * The example of the guide's observability section, which owns the registry of a request and
 * closes it when the request ends.
 */
@Requires(property = "example.scheduled-registry", value = "true")
// tag::holder[]
@RequestScope // <1>
public class RequestDataLoaders {

    private final List<DataLoaderInstrumentation> instrumentations;
    private final ScheduledExecutorService scheduler;
    private ScheduledDataLoaderRegistry registry;

    public RequestDataLoaders(List<DataLoaderInstrumentation> instrumentations,
                              @Named(TaskExecutors.SCHEDULED) ExecutorService scheduler) {
        this.instrumentations = instrumentations;
        this.scheduler = (ScheduledExecutorService) scheduler; // <2>
    }

    public synchronized ScheduledDataLoaderRegistry registry() {
        if (registry == null) { // <3>
            registry = ScheduledDataLoaderRegistry.newScheduledRegistry()
                .scheduledExecutorService(scheduler)
                .instrumentation(new ChainedDataLoaderInstrumentation(instrumentations))
                .register("authors", DataLoaderFactory.newDataLoader((List<String> ids) ->
                    CompletableFuture.completedFuture(ids.stream().map(BookApi::author).toList())))
                .build();
        }
        return registry;
    }

    @PreDestroy // <4>
    public synchronized void close() {
        if (registry != null) {
            registry.close();
        }
    }
}
// end::holder[]
