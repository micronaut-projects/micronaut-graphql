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
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimpleInstrumentationContext;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationCreateStateParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters;
import graphql.language.OperationDefinition;
import graphql.schema.DataFetcher;
import graphql.schema.GraphQLNamedType;
import io.micronaut.context.annotation.Value;
import io.micronaut.core.annotation.Internal;
import io.micronaut.graphql.GraphQLConfiguration;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.concurrent.CompletionStage;

/**
 * Starts a span for each operation, named after the
 * <a href="https://opentelemetry.io/docs/specs/semconv/graphql/graphql-spans/">GraphQL semantic
 * conventions</a>, as a child of the current span, such as that of the HTTP request, and a child
 * span of it for each field that is not resolved by a trivial property fetcher. The data fetcher
 * runs with its span current, so that the spans of the calls it makes are its children.
 *
 * @since 6.0.0
 */
@Internal
@Singleton
final class GraphQLTracingInstrumentation extends SimplePerformantInstrumentation {

    /**
     * The property that turns tracing off.
     */
    static final String ENABLED_CONFIG = GraphQLConfiguration.PREFIX + ".tracing.enabled";

    private static final AttributeKey<String> OPERATION_TYPE = AttributeKey.stringKey("graphql.operation.type");
    private static final AttributeKey<String> OPERATION_NAME = AttributeKey.stringKey("graphql.operation.name");
    private static final AttributeKey<String> FIELD_PATH = AttributeKey.stringKey("graphql.field.path");
    private static final AttributeKey<String> FIELD_COORDINATE = AttributeKey.stringKey("graphql.field.coordinate");

    private final Tracer tracer;
    private final boolean dataFetchers;

    GraphQLTracingInstrumentation(OpenTelemetry openTelemetry,
                                  @Value("${graphql.tracing.data-fetchers:true}") boolean dataFetchers) {
        this.tracer = openTelemetry.getTracer("io.micronaut.graphql");
        this.dataFetchers = dataFetchers;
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
        Span span = tracer.spanBuilder("GraphQL Operation").setParent(parent).startSpan();
        requestState.span = span;
        requestState.context = parent.with(span);
        return SimpleInstrumentationContext.whenCompleted((result, error) -> {
            if (error != null) {
                span.recordException(error);
                span.setStatus(StatusCode.ERROR);
            } else if (result != null && !result.getErrors().isEmpty()) {
                span.setStatus(StatusCode.ERROR, result.getErrors().get(0).getMessage());
            }
            span.end();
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
            if (operation.getName() != null) {
                span.setAttribute(OPERATION_NAME, operation.getName());
                span.updateName(type + " " + operation.getName());
            } else {
                span.updateName(type);
            }
        }
        return null;
    }

    @Override
    public DataFetcher<?> instrumentDataFetcher(DataFetcher<?> dataFetcher, InstrumentationFieldFetchParameters parameters,
                                                @Nullable InstrumentationState state) {
        if (!dataFetchers || parameters.isTrivialDataFetcher() || !(state instanceof State requestState) || requestState.context == null) {
            return dataFetcher;
        }
        Context parent = requestState.context;
        return environment -> {
            String type = environment.getParentType() instanceof GraphQLNamedType named ? named.getName() : "?";
            String coordinate = type + "." + environment.getFieldDefinition().getName();
            Span span = tracer.spanBuilder(coordinate)
                    .setParent(parent)
                    .setAttribute(FIELD_COORDINATE, coordinate)
                    .setAttribute(FIELD_PATH, environment.getExecutionStepInfo().getPath().toString())
                    .startSpan();
            Object value;
            try (Scope ignored = span.makeCurrent()) {
                value = dataFetcher.get(environment);
            } catch (Exception | Error e) {
                end(span, e);
                throw e;
            }
            if (value instanceof CompletionStage<?> stage) {
                stage.whenComplete((result, error) -> end(span, error));
            } else {
                end(span, null);
            }
            return value;
        };
    }

    private static void end(Span span, @Nullable Throwable error) {
        if (error != null) {
            span.recordException(error);
            span.setStatus(StatusCode.ERROR);
        }
        span.end();
    }

    private static final class State implements InstrumentationState {
        private volatile @Nullable Span span;
        private volatile @Nullable Context context;
    }
}
