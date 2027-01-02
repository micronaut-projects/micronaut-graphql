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
import org.dataloader.BatchLoaderEnvironment;
import org.dataloader.DataLoader;
import org.dataloader.DispatchResult;
import org.dataloader.instrumentation.ChainedDataLoaderInstrumentation;
import org.dataloader.instrumentation.DataLoaderInstrumentation;
import org.dataloader.instrumentation.DataLoaderInstrumentationContext;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The data loader instrumentations of an operation, called in order. Unlike a
 * {@link ChainedDataLoaderInstrumentation}, the contexts of the instrumentations that began are
 * always ended, in the reverse order, even if another instrumentation fails to begin or to end,
 * so that an instrumentation that makes a context current while a batch is dispatched, such as
 * that of tracing, always restores the thread.
 *
 * @since 6.0.0
 */
@Internal
final class OperationDataLoaderInstrumentation implements DataLoaderInstrumentation {

    private final List<DataLoaderInstrumentation> delegates;

    OperationDataLoaderInstrumentation(List<DataLoaderInstrumentation> delegates) {
        this.delegates = List.copyOf(delegates);
    }

    /**
     * @param instrumentation an instrumentation
     * @return the instrumentations that it calls, the chains of instrumentations flattened
     */
    static List<DataLoaderInstrumentation> delegates(@Nullable DataLoaderInstrumentation instrumentation) {
        List<DataLoaderInstrumentation> flattened = new ArrayList<>();
        flatten(instrumentation, flattened);
        return flattened;
    }

    private static void flatten(@Nullable DataLoaderInstrumentation instrumentation, List<DataLoaderInstrumentation> into) {
        if (instrumentation instanceof OperationDataLoaderInstrumentation operation) {
            operation.delegates.forEach(delegate -> flatten(delegate, into));
        } else if (instrumentation instanceof ChainedDataLoaderInstrumentation chained) {
            chained.getInstrumentations().forEach(delegate -> flatten(delegate, into));
        } else if (instrumentation != null) {
            into.add(instrumentation);
        }
    }

    /**
     * The instrumentation a data loader keeps, so that registering it in a registry instrumented
     * with the given instrumentation calls each instrumentation once: the registry adds its
     * instrumentation in front of that of the data loader, unless the data loader has the same.
     *
     * @param loader the data loader
     * @param registry the instrumentation of the registry
     * @return the data loader, or a copy of it with the instrumentations of the registry removed
     */
    @SuppressWarnings("java:S1452") // a registry does not know the types of its data loaders
    static DataLoader<?, ?> withoutInstrumentationOf(DataLoader<?, ?> loader, DataLoaderInstrumentation registry) {
        DataLoaderInstrumentation own = loader.getOptions().getInstrumentation();
        if (own == registry) {
            return loader;
        }
        List<DataLoaderInstrumentation> owned = delegates(own);
        Set<DataLoaderInstrumentation> registered = Collections.newSetFromMap(new IdentityHashMap<>());
        registered.addAll(delegates(registry));
        List<DataLoaderInstrumentation> remaining = new ArrayList<>();
        Set<DataLoaderInstrumentation> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (DataLoaderInstrumentation instrumentation : owned) {
            if (!registered.contains(instrumentation) && seen.add(instrumentation)) {
                remaining.add(instrumentation);
            }
        }
        if (remaining.size() == owned.size()) {
            // none of them is called twice
            return loader;
        }
        DataLoaderInstrumentation kept = remaining.isEmpty()
                ? registry
                : remaining.size() == 1 ? remaining.get(0) : new ChainedDataLoaderInstrumentation(remaining);
        return loader.transform(builder -> builder.options(loader.getOptions().transform(options -> options.setInstrumentation(kept))));
    }

    @Override
    public @Nullable DataLoaderInstrumentationContext<Object> beginLoad(DataLoader<?, ?> dataLoader, Object key, Object loadContext) {
        return begin(delegate -> delegate.beginLoad(dataLoader, key, loadContext));
    }

    @Override
    public @Nullable DataLoaderInstrumentationContext<DispatchResult<?>> beginDispatch(DataLoader<?, ?> dataLoader) {
        return begin(delegate -> delegate.beginDispatch(dataLoader));
    }

    @Override
    public @Nullable DataLoaderInstrumentationContext<List<?>> beginBatchLoader(DataLoader<?, ?> dataLoader, List<?> keys,
                                                                                BatchLoaderEnvironment environment) {
        return begin(delegate -> delegate.beginBatchLoader(dataLoader, keys, environment));
    }

    private <T> @Nullable DataLoaderInstrumentationContext<T> begin(
            Function<DataLoaderInstrumentation, @Nullable DataLoaderInstrumentationContext<T>> begin) {
        List<DataLoaderInstrumentationContext<T>> contexts = new ArrayList<>(delegates.size());
        for (DataLoaderInstrumentation delegate : delegates) {
            DataLoaderInstrumentationContext<T> context;
            try {
                context = begin.apply(delegate);
            } catch (RuntimeException | Error e) {
                // the instrumentations that began end, as for a call that failed: each is dispatched
                // and completed with the failure, so that a span ends and a timer records it
                try {
                    end(contexts, started -> {
                        try {
                            started.onDispatched();
                        } finally {
                            started.onCompleted(null, e);
                        }
                    });
                } catch (RuntimeException | Error suppressed) {
                    e.addSuppressed(suppressed);
                }
                throw e;
            }
            if (context != null) {
                contexts.add(context);
            }
        }
        if (contexts.isEmpty()) {
            return null;
        }
        return new DataLoaderInstrumentationContext<>() {
            @Override
            public void onDispatched() {
                end(contexts, DataLoaderInstrumentationContext::onDispatched);
            }

            @Override
            public void onCompleted(@Nullable T result, @Nullable Throwable t) {
                end(contexts, context -> context.onCompleted(result, t));
            }
        };
    }

    /**
     * Ends each context, the last that began first, then throws the first failure.
     */
    private static <T> void end(List<DataLoaderInstrumentationContext<T>> contexts,
                                Consumer<DataLoaderInstrumentationContext<T>> end) {
        Throwable failure = null;
        for (int i = contexts.size() - 1; i >= 0; i--) {
            try {
                end.accept(contexts.get(i));
            } catch (RuntimeException | Error e) {
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        if (failure instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (failure instanceof Error error) {
            throw error;
        }
    }
}
