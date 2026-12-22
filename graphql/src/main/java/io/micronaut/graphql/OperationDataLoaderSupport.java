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
import io.micronaut.context.BeanProvider;
import io.micronaut.core.annotation.Internal;
import org.dataloader.DataLoaderRegistry;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Resolves and populates the {@link DataLoaderRegistry} for an operation.
 *
 * @since 6.0.0
 */
@Internal
final class OperationDataLoaderSupport {

    private final @Nullable BeanProvider<DataLoaderRegistry> dataLoaderRegistry;
    private final List<DataLoaderRegistrar> dataLoaderRegistrars;

    OperationDataLoaderSupport(@Nullable BeanProvider<DataLoaderRegistry> dataLoaderRegistry,
                               List<DataLoaderRegistrar> dataLoaderRegistrars) {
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
            return registry;
        }
        DataLoaderRegistry registered = new DataLoaderRegistry();
        for (DataLoaderRegistrar registrar : dataLoaderRegistrars) {
            registrar.registerDataLoaders(registered, request);
        }
        return registry == null ? registered : registered.combine(registry);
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
