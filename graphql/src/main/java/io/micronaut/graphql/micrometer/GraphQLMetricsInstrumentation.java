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

import graphql.ExecutionResult;
import graphql.execution.DataFetcherResult;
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
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.GraphQLNamedType;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micronaut.core.annotation.Internal;
import io.micronaut.graphql.IncrementalResults;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;

import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Records the {@value GraphQLMetrics#REQUEST} timer of each operation, and the
 * {@value GraphQLMetrics#DATA_FETCHER} timer of each field that is not resolved by a trivial
 * property fetcher, which would add a timer for every field of every object for little insight.
 *
 * @since 6.0.0
 */
@Internal
@Singleton
final class GraphQLMetricsInstrumentation extends SimplePerformantInstrumentation {

    private final MeterRegistry registry;

    GraphQLMetricsInstrumentation(MeterRegistry registry) {
        this.registry = registry;
    }

    @Override
    public @Nullable InstrumentationState createState(InstrumentationCreateStateParameters parameters) {
        return new State(registry.config().clock().monotonicTime());
    }

    @Override
    public @Nullable InstrumentationContext<ExecutionResult> beginExecution(InstrumentationExecutionParameters parameters,
                                                                            @Nullable InstrumentationState state) {
        if (!(state instanceof State requestState)) {
            return null;
        }
        return SimpleInstrumentationContext.whenCompleted((result, error) -> {
            if (result instanceof IncrementalExecutionResult incremental && incremental.getIncrementalItemPublisher() != null && error == null) {
                return;
            }
            recordOperation(requestState, result, error);
        });
    }

    @Override
    public @Nullable InstrumentationContext<ExecutionResult> beginExecuteOperation(InstrumentationExecuteOperationParameters parameters,
                                                                                   @Nullable InstrumentationState state) {
        if (state instanceof State requestState) {
            requestState.operation = parameters.getExecutionContext().getOperationDefinition().getOperation().name().toLowerCase(Locale.ROOT);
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
                        .doOnError(err -> recordOperation(requestState, executionResult, err))
                        .doFinally(signal -> recordOperation(requestState, executionResult, null));
                return CompletableFuture.completedFuture(IncrementalExecutionResultImpl.fromIncrementalExecutionResult(incremental)
                        .incrementalItemPublisher(tracked)
                        .build());
            }
            // Aborted executions (such as depth or complexity rejections) reach instrumentExecutionResult
            // without completing beginExecution's context, so record the timer here if not yet recorded.
            recordOperation(requestState, executionResult, null);
        }
        return super.instrumentExecutionResult(executionResult, parameters, state);
    }

    @Override
    public @Nullable FieldFetchingInstrumentationContext beginFieldFetching(InstrumentationFieldFetchParameters parameters,
                                                                            @Nullable InstrumentationState state) {
        if (parameters.isTrivialDataFetcher()) {
            return null;
        }
        String field = coordinate(parameters.getEnvironment());
        long start = registry.config().clock().monotonicTime();
        return FieldFetchingInstrumentationContext.adapter(SimpleInstrumentationContext.whenCompleted((value, error) -> {
            boolean failed = error != null || (value instanceof DataFetcherResult<?> dfr && dfr.hasErrors());
            Timer.builder(GraphQLMetrics.DATA_FETCHER)
                    .description("The time the data fetchers of fields take, from the call to the value")
                    .tag(GraphQLMetrics.FIELD_TAG, field)
                    .tag(GraphQLMetrics.OUTCOME_TAG, failed ? GraphQLMetrics.ERROR : GraphQLMetrics.SUCCESS)
                    .register(registry)
                    .record(registry.config().clock().monotonicTime() - start, TimeUnit.NANOSECONDS);
        }));
    }

    private void recordOperation(State requestState, @Nullable ExecutionResult result, @Nullable Throwable error) {
        if (!requestState.recorded.compareAndSet(false, true)) {
            return;
        }
        Timer.builder(GraphQLMetrics.REQUEST)
                .description("The time GraphQL operations take, from parsing to the result")
                .tag(GraphQLMetrics.OPERATION_TAG, requestState.operation)
                .tag(GraphQLMetrics.OUTCOME_TAG, outcome(result, error, requestState.deferredErrors))
                .register(registry)
                .record(registry.config().clock().monotonicTime() - requestState.start, TimeUnit.NANOSECONDS);
    }

    /**
     * @return the schema coordinate of the field, such as {@code Query.books}
     */
    static String coordinate(DataFetchingEnvironment environment) {
        String type = environment.getParentType() instanceof GraphQLNamedType named ? named.getName() : "?";
        return type + "." + environment.getFieldDefinition().getName();
    }

    private static String outcome(@Nullable ExecutionResult result, @Nullable Throwable error, boolean deferredErrors) {
        if (error != null || result == null) {
            return GraphQLMetrics.INTERNAL_ERROR;
        }
        if (deferredErrors) {
            // the initial result was delivered, with its data
            return GraphQLMetrics.PARTIAL;
        }
        if (result.getErrors().isEmpty()) {
            return GraphQLMetrics.SUCCESS;
        }
        return result.isDataPresent() ? GraphQLMetrics.PARTIAL : GraphQLMetrics.REQUEST_ERROR;
    }

    private static final class State implements InstrumentationState {
        private final long start;
        private final AtomicBoolean recorded = new AtomicBoolean();
        // the type is known once the document parses and the operation is chosen
        private volatile String operation = "unknown";
        // whether a payload of a deferred fragment or streamed item has errors
        private volatile boolean deferredErrors;

        State(long start) {
            this.start = start;
        }
    }
}
