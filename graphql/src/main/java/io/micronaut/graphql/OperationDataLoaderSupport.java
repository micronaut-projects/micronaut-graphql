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

import graphql.ExecutionInput;
import io.micronaut.aop.InterceptedProxy;
import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanProvider;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.order.OrderUtil;
import org.dataloader.DataLoader;
import org.dataloader.DataLoaderRegistry;
import org.dataloader.instrumentation.DataLoaderInstrumentation;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Resolves and populates the {@link DataLoaderRegistry} for an operation.
 *
 * @since 6.0.0
 */
@Internal
final class OperationDataLoaderSupport {

    private final BeanContext beanContext;
    private final @Nullable BeanProvider<DataLoaderRegistry> dataLoaderRegistry;
    private final List<DataLoaderRegistrar> dataLoaderRegistrars;
    @SuppressWarnings("java:S3077") // volatile publishes the reference, and what it refers to is safe to share
    private volatile @Nullable List<DataLoaderInstrumentation> dataLoaderInstrumentations;

    OperationDataLoaderSupport(BeanContext beanContext,
                               @Nullable BeanProvider<DataLoaderRegistry> dataLoaderRegistry,
                               List<DataLoaderRegistrar> dataLoaderRegistrars) {
        this.beanContext = beanContext;
        this.dataLoaderRegistry = dataLoaderRegistry;
        this.dataLoaderRegistrars = List.copyOf(dataLoaderRegistrars);
    }

    void configure(ExecutionInput.Builder builder, GraphQLRequest request) {
        DataLoaderRegistry registry = dataLoaderRegistry(request);
        if (registry != null) {
            builder.dataLoaderRegistry(registry);
        }
    }

    /**
     * The request's data loader registry: the application's registry bean, with the loaders of
     * the registrars added to a registry of their own, so that a registry bean that is not
     * request scoped is never changed.
     */
    private @Nullable DataLoaderRegistry dataLoaderRegistry(GraphQLRequest request) {
        DataLoaderRegistry registry = dataLoaderRegistry == null ? null : target(dataLoaderRegistry.get());
        if (dataLoaderRegistrars.isEmpty()) {
            // Avoid allocating a registry when no loaders or registrars exist, and preserve any
            // user-supplied registry bean (e.g. ScheduledDataLoaderRegistry) as configured.
            return registry;
        }
        DataLoaderInstrumentation instrumentation = dataLoaderInstrumentation();
        DataLoaderRegistry registered = instrumentation == null
                ? new DataLoaderRegistry()
                // The loaders of the request, including those registered on first use, are instrumented.
                : DataLoaderRegistry.newRegistry().instrumentation(instrumentation).build();
        for (DataLoaderRegistrar registrar : dataLoaderRegistrars) {
            registrar.registerDataLoaders(registered, request);
        }
        if (instrumentation != null) {
            // a data loader that a registrar built with the instrumentations already calls each once
            registered.getDataLoadersMap().forEach((name, loader) -> {
                DataLoader<?, ?> once = OperationDataLoaderInstrumentation.withoutInstrumentationOf(loader, instrumentation);
                if (once != loader) {
                    registered.register(name, once);
                }
            });
        }
        if (registry != null) {
            // As DataLoaderRegistry.combine does, the loaders of the registry bean win. A registry
            // bean built with the instrumentations, as the guide shows, does not call them twice.
            registry.getDataLoadersMap().forEach((name, loader) -> registered.register(name, instrumentation == null
                    ? loader
                    : OperationDataLoaderInstrumentation.withoutInstrumentationOf(loader, instrumentation)));
        }
        return registered;
    }

    /**
     * @return the data loader instrumentation beans, chained, or {@code null} if there are none
     */
    private @Nullable DataLoaderInstrumentation dataLoaderInstrumentation() {
        List<DataLoaderInstrumentation> instrumentations = dataLoaderInstrumentations;
        if (instrumentations == null) {
            List<DataLoaderInstrumentation> beans = new ArrayList<>(beanContext.getBeansOfType(DataLoaderInstrumentation.class));
            OrderUtil.sort(beans);
            instrumentations = List.copyOf(beans);
            dataLoaderInstrumentations = instrumentations;
        }
        if (instrumentations.isEmpty()) {
            return null;
        }
        return instrumentations.size() == 1 ? instrumentations.get(0) : new OperationDataLoaderInstrumentation(instrumentations);
    }

    /**
     * The registry of the current request, rather than the proxy of a request-scoped bean, which
     * looks for the current request each time it is called: GraphQL Java dispatches the registry on
     * the thread that completed the last value it waited for, which may run outside the request.
     */
    private static DataLoaderRegistry target(DataLoaderRegistry registry) {
        return registry instanceof InterceptedProxy<?> proxy && proxy.interceptedTarget() instanceof DataLoaderRegistry target
                ? target
                : registry;
    }
}
