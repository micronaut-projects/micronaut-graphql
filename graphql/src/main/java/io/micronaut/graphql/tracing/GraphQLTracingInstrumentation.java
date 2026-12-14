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

import graphql.ExecutionResult;
import graphql.GraphQLContext;
import graphql.execution.DataFetcherResult;
import graphql.execution.ResultPath;
import graphql.execution.instrumentation.FieldFetchingInstrumentationContext;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimpleInstrumentationContext;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationCreateStateParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters;
import graphql.incremental.DelayedIncrementalPartialResult;
import graphql.incremental.IncrementalExecutionResult;
import graphql.incremental.IncrementalExecutionResultImpl;
import graphql.language.OperationDefinition;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.GraphQLNamedType;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.propagation.ThreadPropagatedContextElement;
import io.micronaut.graphql.IncrementalResults;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Starts a span for each operation, with the attributes of the
 * <a href="https://opentelemetry.io/docs/specs/semconv/graphql/graphql-spans/">GraphQL semantic
 * conventions</a>, as a child of the current span, such as that of the HTTP request, and a child
 * span of it for each field that is not resolved by a trivial property fetcher. The span of a
 * field ends once its value is fetched, a {@code CompletionStage} or a {@code Publisher}
 * included, and its data fetcher runs with it current, so that the spans of the calls it makes
 * are its children.
 *
 * @since 6.0.0
 */
@Internal
@Singleton
final class GraphQLTracingInstrumentation extends SimplePerformantInstrumentation {

    static final String TRACE_CONTEXT_KEY = GraphQLTracingInstrumentation.class.getName() + ".context";

    private static final AttributeKey<String> OPERATION_TYPE = AttributeKey.stringKey("graphql.operation.type");
    private static final AttributeKey<String> OPERATION_NAME = AttributeKey.stringKey("graphql.operation.name");
    private static final AttributeKey<String> FIELD_PATH = AttributeKey.stringKey("graphql.field.path");
    private static final AttributeKey<String> FIELD_COORDINATE = AttributeKey.stringKey("graphql.field.coordinate");

    private final Tracer tracer;
    private final boolean dataFetchers;

    GraphQLTracingInstrumentation(OpenTelemetry openTelemetry, GraphQLTracingConfiguration configuration) {
        this.tracer = openTelemetry.getTracer("io.micronaut.graphql");
        this.dataFetchers = configuration.isDataFetchers();
    }

    @Override
    public @Nullable InstrumentationState createState(InstrumentationCreateStateParameters parameters) {
        return new State();
    }

    @Override
    public @Nullable InstrumentationContext<ExecutionResult> beginExecution(InstrumentationExecutionParameters parameters,
                                                                            @Nullable InstrumentationState state) {
        if (!(state instanceof State requestState)) {
            return null;
        }
        Context parent = Context.current();
        boolean hasParent = Span.fromContext(parent).getSpanContext().isValid();
        Span span = tracer.spanBuilder("GraphQL Operation")
                .setParent(parent)
                .setSpanKind(hasParent ? SpanKind.INTERNAL : SpanKind.SERVER)
                .startSpan();
        Context operationContext = parent.with(span);
        requestState.span = span;
        requestState.context = operationContext;
        if (parameters != null) {
            GraphQLContext graphQLContext = parameters.getGraphQLContext();
            if (graphQLContext != null) {
                graphQLContext.put(TRACE_CONTEXT_KEY, operationContext);
            }
        }
        return SimpleInstrumentationContext.whenCompleted((result, error) -> {
            if (result instanceof IncrementalExecutionResult incremental && incremental.getIncrementalItemPublisher() != null && error == null) {
                return;
            }
            finish(requestState, result, error);
        });
    }

    @Override
    public @Nullable InstrumentationContext<ExecutionResult> beginExecuteOperation(InstrumentationExecuteOperationParameters parameters,
                                                                                   @Nullable InstrumentationState state) {
        if (state instanceof State requestState && requestState.span != null) {
            OperationDefinition operation = parameters.getExecutionContext().getOperationDefinition();
            String type = operation.getOperation().name().toLowerCase(Locale.ROOT);
            Span span = requestState.span;
            span.setAttribute(OPERATION_TYPE, type);
            // named after the type alone: clients choose the names of operations, without bound
            span.updateName(type);
            if (operation.getName() != null) {
                span.setAttribute(OPERATION_NAME, operation.getName());
            }
        }
        return null;
    }

    @Override
    public CompletableFuture<ExecutionResult> instrumentExecutionResult(ExecutionResult executionResult,
                                                                      InstrumentationExecutionParameters parameters,
                                                                      @Nullable InstrumentationState state) {
        if (state instanceof State requestState) {
            if (executionResult instanceof IncrementalExecutionResult incremental
                    && incremental.getIncrementalItemPublisher() != null) {
                // a deferred fragment that fails gives a payload with errors, and the payloads end normally
                Publisher<DelayedIncrementalPartialResult> tracked = Flux.from(incremental.getIncrementalItemPublisher())
                        .doOnNext(payload -> {
                            if (IncrementalResults.hasErrors(payload)) {
                                requestState.deferredErrors = true;
                            }
                        })
                        .doOnError(err -> finish(requestState, executionResult, err))
                        .doFinally(signal -> finish(requestState, executionResult, null));
                return CompletableFuture.completedFuture(IncrementalExecutionResultImpl.fromIncrementalExecutionResult(incremental)
                        .incrementalItemPublisher(tracked)
                        .build());
            }
            // Aborted executions reach instrumentExecutionResult without completing beginExecution's context.
            finish(requestState, executionResult, null);
        }
        return super.instrumentExecutionResult(executionResult, parameters, state);
    }

    @Override
    public @Nullable FieldFetchingInstrumentationContext beginFieldFetching(InstrumentationFieldFetchParameters parameters,
                                                                           @Nullable InstrumentationState state) {
        if (!dataFetchers || parameters.isTrivialDataFetcher() || !(state instanceof State requestState) || requestState.context == null) {
            return null;
        }
        DataFetchingEnvironment environment = parameters.getEnvironment();
        String type = environment.getParentType() instanceof GraphQLNamedType named ? named.getName() : "?";
        String coordinate = type + "." + environment.getFieldDefinition().getName();
        ResultPath path = environment.getExecutionStepInfo().getPath();
        Span span = tracer.spanBuilder(coordinate)
                .setParent(requestState.context)
                .setAttribute(FIELD_COORDINATE, coordinate)
                .setAttribute(FIELD_PATH, path.toString())
                .startSpan();
        try {
            // GraphQL Java gives the data fetcher of this fetch the same parameters, and the fetches
            // of a field can overlap, such as those of events of a subscription.
            requestState.fields.put(parameters, span);
            // Completed once the value is fetched, a CompletionStage or a Publisher included.
            return FieldFetchingInstrumentationContext.adapter(SimpleInstrumentationContext.whenCompleted((value, error) -> {
                requestState.fields.remove(parameters);
                if (error != null) {
                    span.recordException(error);
                    span.setStatus(StatusCode.ERROR);
                } else if (value instanceof DataFetcherResult<?> dfr && dfr.hasErrors()) {
                    span.setStatus(StatusCode.ERROR);
                }
                span.end();
            }));
        } catch (RuntimeException | Error e) {
            requestState.fields.remove(parameters);
            span.recordException(e);
            span.setStatus(StatusCode.ERROR);
            span.end();
            throw e;
        }
    }

    @Override
    public DataFetcher<?> instrumentDataFetcher(DataFetcher<?> dataFetcher, InstrumentationFieldFetchParameters parameters,
                                                @Nullable InstrumentationState state) {
        if (parameters.isTrivialDataFetcher() || !(state instanceof State requestState) || requestState.context == null) {
            return dataFetcher;
        }
        Context operation = requestState.context;
        // Propagate the field span when field tracing is enabled, or the operation context when data-fetchers=false.
        Span span = dataFetchers ? requestState.fields.remove(parameters) : null;
        Context field = span != null ? operation.with(span) : operation;
        return environment -> {
            // In the context of the operation, with its baggage, whatever the thread, and in the
            // propagated context, which carries it to a resolver method that runs on another
            // thread, such as a blocking method that is offloaded.
            try (PropagatedContext.Scope ignored = PropagatedContext.getOrEmpty().plus(new ContextElement(field, operation)).propagate()) {
                return dataFetcher.get(environment);
            }
        };
    }

    private static void finish(State requestState, @Nullable ExecutionResult result, @Nullable Throwable error) {
        if (!requestState.completed.compareAndSet(false, true)) {
            return;
        }
        Span span = requestState.span;
        if (span != null) {
            if (error != null) {
                span.recordException(error);
                span.setStatus(StatusCode.ERROR);
            } else if (requestState.deferredErrors || result != null && !result.getErrors().isEmpty()) {
                // Without a description: the messages of errors can hold data of the request.
                span.setStatus(StatusCode.ERROR);
            }
            span.end();
        }
        synchronized (requestState.fields) {
            requestState.fields.values().forEach(Span::end);
            requestState.fields.clear();
        }
    }

    /**
     * Makes an OpenTelemetry context current on the thread of the propagated context.
     *
     * @param context the context
     * @param operation the context of the operation it is part of
     */
    record ContextElement(Context context, Context operation) implements ThreadPropagatedContextElement<Scope> {

        @Override
        public Scope updateThreadContext() {
            return context.makeCurrent();
        }

        @Override
        public void restoreThreadContext(Scope scope) {
            scope.close();
        }
    }

    private static final class State implements InstrumentationState {
        private final AtomicBoolean completed = new AtomicBoolean();
        private volatile @Nullable Span span;
        private volatile @Nullable Context context;
        // whether a payload of a deferred fragment or streamed item has errors
        private volatile boolean deferredErrors;
        // By the identity of the parameters of each fetch.
        private final Map<InstrumentationFieldFetchParameters, Span> fields = Collections.synchronizedMap(new IdentityHashMap<>());
    }
}
