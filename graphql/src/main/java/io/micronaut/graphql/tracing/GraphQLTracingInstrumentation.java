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
import graphql.incremental.IncrementalExecutionResult;
import graphql.incremental.IncrementalExecutionResultImpl;
import graphql.language.OperationDefinition;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.GraphQLNamedType;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.propagation.ThreadPropagatedContextElement;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.graphql.GraphQLRequestObserver;
import io.micronaut.graphql.GraphQLRequestOutcome;
import io.micronaut.graphql.OperationPropagatedContext;
import io.micronaut.graphql.StreamErrors;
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
import java.util.concurrent.atomic.AtomicReference;

/**
 * Starts a span for each request that the {@link io.micronaut.graphql.GraphQLExecutor} executes,
 * which ends once its result completes in any way, with the attributes of the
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
final class GraphQLTracingInstrumentation extends SimplePerformantInstrumentation implements GraphQLRequestObserver {

    static final String TRACE_CONTEXT_KEY = GraphQLTracingInstrumentation.class.getName() + ".context";

    private static final AttributeKey<String> OPERATION_TYPE = AttributeKey.stringKey("graphql.operation.type");
    private static final AttributeKey<String> OPERATION_NAME = AttributeKey.stringKey("graphql.operation.name");
    private static final AttributeKey<String> FIELD_PATH = AttributeKey.stringKey("graphql.field.path");
    private static final AttributeKey<String> FIELD_COORDINATE = AttributeKey.stringKey("graphql.field.coordinate");
    private static final AttributeKey<String> OUTCOME = AttributeKey.stringKey("graphql.outcome");
    private static final AttributeKey<String> EXCEPTION_TYPE = AttributeKey.stringKey("exception.type");

    private final Tracer tracer;
    private final boolean dataFetchers;

    GraphQLTracingInstrumentation(OpenTelemetry openTelemetry, GraphQLTracingConfiguration configuration) {
        this.tracer = openTelemetry.getTracer("io.micronaut.graphql");
        this.dataFetchers = configuration.isDataFetchers();
    }

    @Override
    public Observation observe(GraphQLRequest request) {
        Context parent = Context.current();
        boolean hasParent = Span.fromContext(parent).getSpanContext().isValid();
        Span span = tracer.spanBuilder("GraphQL Operation")
                .setParent(parent)
                .setSpanKind(hasParent ? SpanKind.INTERNAL : SpanKind.SERVER)
                .startSpan();
        return new OperationSpan(span, parent.with(span), new AtomicReference<>());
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
        GraphQLContext graphQLContext = parameters.getGraphQLContext();
        OperationSpan operation = graphQLContext.get(OperationSpan.class);
        // without the executor, which owns the span of the operation, its fields are children of the current span
        Context operationContext = operation != null ? operation.context : Context.current();
        requestState.span = operation != null ? operation.span : null;
        if (operation != null) {
            operation.fields.set(requestState);
        }
        requestState.context = operationContext;
        graphQLContext.put(TRACE_CONTEXT_KEY, operationContext);
        return SimpleInstrumentationContext.whenCompleted((result, error) -> {
            if (!hasPayloads(result)) {
                finish(requestState);
            }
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
            if (hasPayloads(executionResult)) {
                // the fields of the deferred fragments are still fetched: their spans end by the last payload
                IncrementalExecutionResult incremental = (IncrementalExecutionResult) executionResult;
                return CompletableFuture.completedFuture(IncrementalExecutionResultImpl.fromIncrementalExecutionResult(incremental)
                        .incrementalItemPublisher(Flux.from(incremental.getIncrementalItemPublisher()).doFinally(signal -> requestState.end()))
                        .build());
            }
            // Aborted executions reach instrumentExecutionResult without completing beginExecution's context.
            finish(requestState);
            if (isStream(executionResult)) {
                // the events, whose fields are fetched after the result: their spans end by the end of the stream
                Flux<?> events = Flux.from((Publisher<?>) executionResult.getData()).doFinally(signal -> requestState.end());
                return CompletableFuture.completedFuture(executionResult.transform(builder -> builder.data(events)));
            }
        }
        return super.instrumentExecutionResult(executionResult, parameters, state);
    }

    /**
     * @return whether the payloads of deferred fragments follow a result
     */
    private static boolean hasPayloads(@Nullable ExecutionResult result) {
        return result instanceof IncrementalExecutionResult incremental && incremental.getIncrementalItemPublisher() != null;
    }

    /**
     * @return whether the events of a subscription follow a result
     */
    private static boolean isStream(@Nullable ExecutionResult result) {
        return result != null && result.isDataPresent() && result.getData() instanceof Publisher<?>;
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
        ActiveSpan active = new ActiveSpan(span);
        try {
            // Track pending hand-off to instrumentDataFetcher separately from all active spans so
            // timeout/cancellation ends uncompleted spans without double-ending them.
            requestState.pendingContext.put(parameters, span);
            requestState.activeSpans.put(parameters, active);
            if (requestState.over) {
                // the request ended while the span was started: nothing else ends it before its value is fetched
                requestState.endFields();
            }
            // Completed once the value is fetched, a CompletionStage or a Publisher included.
            return FieldFetchingInstrumentationContext.adapter(SimpleInstrumentationContext.whenCompleted((value, error) -> {
                requestState.pendingContext.remove(parameters);
                requestState.activeSpans.remove(parameters);
                if (error != null) {
                    failed(span, error);
                } else if (value instanceof DataFetcherResult<?> dfr && dfr.hasErrors()) {
                    span.setStatus(StatusCode.ERROR);
                }
                active.end();
            }));
        } catch (RuntimeException | Error e) {
            requestState.pendingContext.remove(parameters);
            requestState.activeSpans.remove(parameters);
            failed(span, e);
            active.end();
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
        Span span = dataFetchers ? requestState.pendingContext.remove(parameters) : null;
        Context field = span != null ? operation.with(span) : operation;
        return environment -> {
            // In the context of the operation, with its baggage, whatever the thread, and in the
            // propagated context, which carries it to a resolver method that runs on another
            // thread, such as a blocking method that is offloaded.
            // On top of the propagated context of the operation, rather than that of whatever else
            // the thread runs.
            PropagatedContext context = OperationPropagatedContext.of(environment.getGraphQlContext());
            return context.plus(new ContextElement(field, operation)).propagateCall(() -> dataFetcher.get(environment));
        };
    }

    /**
     * Marks a span as failed, with the type of the exception, but not its message or its stack
     * trace, which can hold data of the request, such as the values of arguments.
     *
     * @param span the span
     * @param error the exception
     */
    static void failed(Span span, Throwable error) {
        span.setAttribute(EXCEPTION_TYPE, StreamErrors.unwrap(error).getClass().getName());
        span.setStatus(StatusCode.ERROR);
    }

    /**
     * Ends the spans of the fields that have no value yet, once the execution ends, with its last
     * payload if it defers fragments. The events of a subscription, whose fields have spans of
     * their own, follow.
     */
    private static void finish(State requestState) {
        if (requestState.completed.compareAndSet(false, true)) {
            requestState.endFields();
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
        public void restoreThreadContext(@Nullable Scope scope) {
            if (scope != null) {
                scope.close();
            }
        }
    }

    /**
     * The span of a request, which ends when its result completes.
     *
     * @param span the span
     * @param context the context of the operation, with the span
     * @param fields the state of the execution, once it has begun, with the spans of its fields
     */
    private record OperationSpan(Span span, Context context, AtomicReference<@Nullable State> fields) implements Observation {

        @Override
        public void complete(GraphQLRequestOutcome outcome, @Nullable ExecutionResult result, @Nullable Throwable error) {
            State execution = fields.get();
            if (execution != null && !isStream(result)) {
                // a request that times out or is cancelled does not wait for a data fetcher that blocks its thread
                execution.end();
            }
            span.setAttribute(OUTCOME, outcome.name());
            if (error != null && outcome != GraphQLRequestOutcome.CANCELLED) {
                failed(span, error);
            }
            if (outcome != GraphQLRequestOutcome.SUCCESS && outcome != GraphQLRequestOutcome.CANCELLED) {
                // Without a description: the messages of errors can hold data of the request.
                span.setStatus(StatusCode.ERROR);
            }
            span.end();
        }
    }

    private static final class ActiveSpan {
        private final Span span;
        private final AtomicBoolean ended = new AtomicBoolean();

        private ActiveSpan(Span span) {
            this.span = span;
        }

        private void end() {
            if (ended.compareAndSet(false, true)) {
                span.end();
            }
        }
    }

    @SuppressWarnings("java:S3077") // volatile publishes the references, and what they refer to is safe to share
    private static final class State implements InstrumentationState {
        private final AtomicBoolean completed = new AtomicBoolean();
        /**
         * Whether the request is over: for a subscription, once the stream of its events ends.
         */
        private volatile boolean over;
        private volatile @Nullable Span span;
        private volatile @Nullable Context context;
        // By the identity of the parameters of each fetch.
        private final Map<InstrumentationFieldFetchParameters, Span> pendingContext = Collections.synchronizedMap(new IdentityHashMap<>());
        private final Map<InstrumentationFieldFetchParameters, ActiveSpan> activeSpans = Collections.synchronizedMap(new IdentityHashMap<>());

        /**
         * Ends the spans of the fields that have no value yet, and of any that begins after this.
         */
        private void end() {
            over = true;
            endFields();
        }

        private void endFields() {
            pendingContext.clear();
            synchronized (activeSpans) {
                activeSpans.values().forEach(ActiveSpan::end);
                activeSpans.clear();
            }
        }
    }
}
