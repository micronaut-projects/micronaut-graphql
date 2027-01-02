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

import graphql.ErrorClassification;
import graphql.ExecutionResult;
import graphql.execution.DataFetcherResult;
import graphql.execution.instrumentation.FieldFetchingInstrumentationContext;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimpleInstrumentationContext;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.GraphQLNamedType;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micronaut.core.annotation.Internal;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.graphql.GraphQLRequestObserver;
import io.micronaut.graphql.GraphQLRequestOutcome;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

/**
 * Records the {@value GraphQLMetrics#REQUEST} timer of each request that the
 * {@link io.micronaut.graphql.GraphQLExecutor} executes, once its result completes in any way,
 * and the {@value GraphQLMetrics#DATA_FETCHER} timer of each field that is not resolved by a
 * trivial property fetcher, which would add a timer for every field of every object for little
 * insight.
 *
 * @since 6.0.0
 */
@Internal
@Singleton
final class GraphQLMetricsInstrumentation extends SimplePerformantInstrumentation implements GraphQLRequestObserver {

    private final MeterRegistry registry;
    private final Meter.MeterProvider<Timer> requests;
    private final Meter.MeterProvider<Timer> dataFetchers;

    GraphQLMetricsInstrumentation(MeterRegistry registry) {
        this.registry = registry;
        this.requests = Timer.builder(GraphQLMetrics.REQUEST)
                .description("The time GraphQL requests take, from their receipt to their result")
                .withRegistry(registry);
        this.dataFetchers = Timer.builder(GraphQLMetrics.DATA_FETCHER)
                .description("The time the data fetchers of fields take, from the call to the value")
                .withRegistry(registry);
    }

    @Override
    public Observation observe(GraphQLRequest request) {
        return new RequestTimer(registry, requests);
    }

    @Override
    public @Nullable InstrumentationContext<ExecutionResult> beginExecuteOperation(InstrumentationExecuteOperationParameters parameters,
                                                                                   @Nullable InstrumentationState state) {
        RequestTimer timer = parameters.getExecutionContext().getGraphQLContext().get(RequestTimer.class);
        if (timer != null) {
            timer.operation = parameters.getExecutionContext().getOperationDefinition().getOperation().name().toLowerCase(Locale.ROOT);
        }
        return null;
    }

    @Override
    public @Nullable FieldFetchingInstrumentationContext beginFieldFetching(InstrumentationFieldFetchParameters parameters,
                                                                            @Nullable InstrumentationState state) {
        if (parameters.isTrivialDataFetcher()) {
            return null;
        }
        DataFetchingEnvironment environment = parameters.getEnvironment();
        String field = environment.getFieldDefinition().getName();
        String coordinate = coordinate(environment);
        long start = registry.config().clock().monotonicTime();
        return FieldFetchingInstrumentationContext.adapter(SimpleInstrumentationContext.whenCompleted((value, error) -> {
            String errorType = error != null ? errorType(error) : errorType(value);
            // from the failure itself, as an application's error classification may be named NONE
            boolean failed = error != null || value instanceof DataFetcherResult<?> result && result.hasErrors();
            dataFetchers.withTags(
                            GraphQLMetrics.FIELD_TAG, field,
                            GraphQLMetrics.FIELD_COORDINATE_TAG, coordinate,
                            GraphQLMetrics.OUTCOME_TAG, failed ? GraphQLMetrics.ERROR : GraphQLMetrics.SUCCESS,
                            GraphQLMetrics.ERROR_TYPE_TAG, errorType)
                    .record(registry.config().clock().monotonicTime() - start, TimeUnit.NANOSECONDS);
        }));
    }

    /**
     * @return the schema coordinate of the field, such as {@code Query.books}
     */
    static String coordinate(DataFetchingEnvironment environment) {
        String type = environment.getParentType() instanceof GraphQLNamedType named ? named.getName() : "?";
        return type + "." + environment.getFieldDefinition().getName();
    }

    /**
     * @return the simple name of the class of the exception, unwrapped from a
     * {@link CompletionException}
     */
    static String errorType(Throwable error) {
        Throwable cause = error;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return nonEmptyClassName(cause.getClass(), "unknown");
    }

    /**
     * @return the classification of the first error of a {@link DataFetcherResult} that has
     * errors, as bounded as the classifications of the schema's errors, or {@value GraphQLMetrics#NONE}
     */
    @SuppressWarnings("java:S2583") // an error class of the application may have no classification
    private static String errorType(@Nullable Object value) {
        if (value instanceof DataFetcherResult<?> result && result.hasErrors()) {
            ErrorClassification classification = result.getErrors().get(0).getErrorType();
            if (classification instanceof Enum<?> constant) {
                return constant.name();
            }
            return classification == null ? GraphQLMetrics.ERROR : nonEmptyClassName(classification.getClass(), GraphQLMetrics.ERROR);
        }
        return GraphQLMetrics.NONE;
    }

    private static String nonEmptyClassName(Class<?> type, String fallback) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            String simple = current.getSimpleName();
            if (!simple.isEmpty()) {
                return simple;
            }
        }
        return fallback;
    }

    /**
     * Records the timer of a request when its result completes.
     */
    private static final class RequestTimer implements Observation {
        private final MeterRegistry registry;
        private final Meter.MeterProvider<Timer> requests;
        private final long start;
        // the type is known once the document parses and the operation is chosen
        private volatile String operation = GraphQLMetrics.UNKNOWN_OPERATION;

        RequestTimer(MeterRegistry registry, Meter.MeterProvider<Timer> requests) {
            this.registry = registry;
            this.requests = requests;
            this.start = registry.config().clock().monotonicTime();
        }

        @Override
        public void complete(GraphQLRequestOutcome outcome, @Nullable ExecutionResult result, @Nullable Throwable error) {
            requests.withTags(
                            GraphQLMetrics.OPERATION_TAG, operation,
                            GraphQLMetrics.OUTCOME_TAG, outcome.name())
                    .record(registry.config().clock().monotonicTime() - start, TimeUnit.NANOSECONDS);
        }
    }
}
