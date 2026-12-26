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
import org.dataloader.DataLoader;
import org.dataloader.DataLoaderRegistry;
import org.dataloader.instrumentation.DataLoaderInstrumentation;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * The instrumented data loader registry of an operation. A data loader that was built with instrumentations of the
 * registry calls each of them once. That is settled as the data loader is registered, so that the one that
 * {@link #registerAndGet} returns is the one that is dispatched.
 *
 * @since 6.0.0
 */
@Internal
final class OperationDataLoaderRegistry extends DataLoaderRegistry {

    private final DataLoaderInstrumentation operationInstrumentation;

    OperationDataLoaderRegistry(DataLoaderInstrumentation instrumentation) {
        super(new ConcurrentHashMap<>(), instrumentation);
        this.operationInstrumentation = instrumentation;
    }

    @Override
    public DataLoaderRegistry register(DataLoader<?, ?> dataLoader) {
        return super.register(once(dataLoader));
    }

    @Override
    public DataLoaderRegistry register(String key, DataLoader<?, ?> dataLoader) {
        return super.register(key, once(dataLoader));
    }

    @Override
    public <K, V> DataLoader<K, V> registerAndGet(String key, DataLoader<?, ?> dataLoader) {
        return super.registerAndGet(key, once(dataLoader));
    }

    @Override
    public <K, V> DataLoader<K, V> computeIfAbsent(String key, Function<String, DataLoader<?, ?>> mappingFunction) {
        return super.computeIfAbsent(key, name -> once(mappingFunction.apply(name)));
    }

    private DataLoader<?, ?> once(DataLoader<?, ?> dataLoader) {
        return OperationDataLoaderInstrumentation.withoutInstrumentationOf(dataLoader, operationInstrumentation);
    }
}
