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
package io.micronaut.graphql.tracing;

import graphql.GraphQLContext;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.order.Ordered;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.graphql.OperationContextProvider;
import io.micronaut.graphql.OperationPropagatedContext;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import jakarta.inject.Singleton;
import org.dataloader.BatchLoaderEnvironment;
import org.dataloader.DataLoader;
import org.dataloader.instrumentation.DataLoaderInstrumentation;
import org.dataloader.instrumentation.DataLoaderInstrumentationContext;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Propagates the operation OpenTelemetry context into {@link DataLoader} batch calls and starts a
 * child span for each batch when {@link GraphQLTracingConfiguration#isDataFetchers()} is enabled.
 *
 * <p>A batch is dispatched when GraphQL Java decides, often once the data fetcher that loaded its
 * keys has returned, on whichever thread. Its parent is the operation of the GraphQL context the
 * data loader gives its batch loader, or else the operation whose data fetcher last loaded a key
 * with it, and only then the current context.</p>
 *
 * <p>Ordered last, so that no instrumentation that begins after it can fail while its context is
 * current, and the context it makes current is restored when the batch loader has been called,
 * on the thread that called it.</p>
 *
 * @since 6.0.0
 */
@Internal
@Singleton
final class GraphQLDataLoaderTracing implements DataLoaderInstrumentation, Ordered {

    private static final AttributeKey<String> LOADER_NAME = AttributeKey.stringKey("graphql.dataloader.name");
    private static final AttributeKey<Long> BATCH_SIZE = AttributeKey.longKey("graphql.dataloader.batch.size");

    private final Tracer tracer;
    private final boolean dataFetchers;
    // the operation that last loaded a key with each data loader, while it can be dispatched
    private final Map<DataLoader<?, ?>, Context> operations = Collections.synchronizedMap(new WeakHashMap<>());

    GraphQLDataLoaderTracing(OpenTelemetry openTelemetry, GraphQLTracingConfiguration configuration) {
        this.tracer = openTelemetry.getTracer("io.micronaut.graphql");
        this.dataFetchers = configuration.isDataFetchers();
    }

    @Override
    public int getOrder() {
        return LOWEST_PRECEDENCE;
    }

    @Override
    public @Nullable DataLoaderInstrumentationContext<Object> beginLoad(DataLoader<?, ?> dataLoader, Object key, Object loadContext) {
        if (!(dataLoader.getOptions().getBatchLoaderContextProvider() instanceof OperationContextProvider provider)
                || !provider.graphQLContext().hasKey(GraphQLTracingInstrumentation.TRACE_CONTEXT_KEY)) {
            rememberOperation(dataLoader);
        }
        // otherwise each batch finds its operation there, so the map, and its lock, are not needed for each key
        return null;
    }

    private void rememberOperation(DataLoader<?, ?> dataLoader) {
        // a data fetcher loads keys in the propagated context of its field
        Context operation = PropagatedContext.getOrEmpty()
                .find(GraphQLTracingInstrumentation.ContextElement.class)
                .map(GraphQLTracingInstrumentation.ContextElement::operation)
                .orElse(null);
        if (operation != null && operations.get(dataLoader) != operation) {
            operations.put(dataLoader, operation);
        }
    }

    @Override
    public DataLoaderInstrumentationContext<List<?>> beginBatchLoader(DataLoader<?, ?> dataLoader, List<?> keys,
                                                                      BatchLoaderEnvironment environment) {
        Context parent = parentContext(dataLoader, environment);
        Span span;
        Context batchContext;
        if (dataFetchers) {
            String rawName = dataLoader.getName();
            String name = rawName == null || rawName.isBlank() ? "unknown" : rawName;
            span = tracer.spanBuilder("dataloader " + name)
                    .setParent(parent)
                    .setAttribute(LOADER_NAME, name)
                    .setAttribute(BATCH_SIZE, (long) keys.size())
                    .startSpan();
            batchContext = parent.with(span);
        } else {
            span = null;
            batchContext = parent;
        }
        Thread thread = Thread.currentThread();
        AtomicBoolean restored = new AtomicBoolean();
        // last, once nothing that can fail remains to be done before the batch loader is called
        // on top of the propagated context of the operation, when the data loader gives it
        PropagatedContext base = environment != null && environment.getContext() instanceof GraphQLContext graphQLContext
                ? OperationPropagatedContext.of(graphQLContext)
                : PropagatedContext.getOrEmpty();
        PropagatedContext.Scope scope = base
                .plus(new GraphQLTracingInstrumentation.ContextElement(batchContext, parent))
                .propagateIfSupported();
        return new DataLoaderInstrumentationContext<>() {
            private void closeScope() {
                // once, and only on the thread whose context it restores
                if (Thread.currentThread() == thread && restored.compareAndSet(false, true)) {
                    scope.close();
                }
            }

            @Override
            public void onDispatched() {
                closeScope();
            }

            @Override
            public void onCompleted(@Nullable List<?> result, @Nullable Throwable error) {
                try {
                    closeScope();
                } finally {
                    if (span != null) {
                        if (error != null) {
                            GraphQLTracingInstrumentation.failed(span, error);
                        }
                        span.end();
                    }
                }
            }
        };
    }

    private Context parentContext(DataLoader<?, ?> dataLoader, @Nullable BatchLoaderEnvironment environment) {
        if (environment != null && environment.getContext() instanceof GraphQLContext graphQLContext) {
            Context context = graphQLContext.get(GraphQLTracingInstrumentation.TRACE_CONTEXT_KEY);
            if (context != null) {
                return context;
            }
        }
        Context operation = operations.get(dataLoader);
        return operation != null ? operation : Context.current();
    }
}
