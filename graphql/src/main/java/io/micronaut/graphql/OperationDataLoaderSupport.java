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
import io.micronaut.context.BeanProvider;
import io.micronaut.core.annotation.Internal;
import org.dataloader.DataLoaderRegistry;
import org.jspecify.annotations.Nullable;

/**
 * Resolves the {@link DataLoaderRegistry} for an operation.
 *
 * @since 6.0.0
 */
@Internal
final class OperationDataLoaderSupport {

    private final @Nullable BeanProvider<DataLoaderRegistry> dataLoaderRegistry;

    OperationDataLoaderSupport(@Nullable BeanProvider<DataLoaderRegistry> dataLoaderRegistry) {
        this.dataLoaderRegistry = dataLoaderRegistry;
    }

    void configure(ExecutionInput.Builder builder) {
        if (dataLoaderRegistry != null) {
            builder.dataLoaderRegistry(dataLoaderRegistry.get());
        }
    }
}
