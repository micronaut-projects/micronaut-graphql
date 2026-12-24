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
import graphql.ExecutionResult;
import graphql.analysis.FieldComplexityCalculator;
import graphql.execution.AbortExecutionException;
import graphql.execution.ExecutionContext;
import graphql.execution.conditional.ConditionalNodes;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters;
import graphql.language.DirectivesContainer;
import graphql.language.OperationDefinition;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Enforces query depth and complexity limits with memoised expanded fragment counting by default,
 * optional deduplicated mode, observe-only logging, {@link FieldComplexityCalculator} weighting,
 * and {@link GraphQLProtectionListener} notifications.
 *
 * <p>Uses saturating {@code long} arithmetic clamped to {@link Integer#MAX_VALUE} so neither
 * reused fragment DAGs nor custom calculators can overflow past the limit.</p>
 */
final class ExecutionLimitsInstrumentation extends SimplePerformantInstrumentation {

    private static final Logger LOG = LoggerFactory.getLogger(ExecutionLimitsInstrumentation.class);
    private static final ConditionalNodes CONDITIONAL_NODES = new ConditionalNodes();

    private final @Nullable Integer maxDepth;
    private final @Nullable Integer maxComplexity;
    private final GraphQLExecutionConfiguration.LimitsConfiguration.FragmentCounting countFragments;
    private final boolean observeOnlyDepth;
    private final boolean observeOnlyComplexity;
    private final @Nullable FieldComplexityCalculator complexityCalculator;
    private final List<GraphQLProtectionListener> listeners;

    ExecutionLimitsInstrumentation(GraphQLExecutionConfiguration.LimitsConfiguration limits,
                                   @Nullable FieldComplexityCalculator complexityCalculator,
                                   List<GraphQLProtectionListener> listeners) {
        this.maxDepth = limits.getMaxDepth();
        this.maxComplexity = limits.getMaxComplexity();
        this.countFragments = limits.getCountFragments();
        this.observeOnlyDepth = limits.isObserveOnlyDepth();
        this.observeOnlyComplexity = limits.isObserveOnlyComplexity();
        this.complexityCalculator = complexityCalculator;
        this.listeners = List.copyOf(listeners);
    }

    @Override
    public InstrumentationContext<ExecutionResult> beginExecuteOperation(InstrumentationExecuteOperationParameters parameters,
                                                                         @Nullable InstrumentationState state) {
        GraphQLProtectionMeasurement measurement = measure(parameters.getExecutionContext());
        for (GraphQLProtectionListener listener : listeners) {
            report(listener, measurement, parameters.getExecutionContext().getExecutionInput());
        }
        if (measurement.depthExceeded()) {
            exceeded("depth", measurement, observeOnlyDepth, measurement.depth(), maxDepth);
        }
        if (measurement.complexityExceeded()) {
            exceeded("complexity", measurement, observeOnlyComplexity, measurement.complexity(), maxComplexity);
        }
        return super.beginExecuteOperation(parameters, state);
    }

    private GraphQLProtectionMeasurement measure(ExecutionContext ctx) {
        OperationDefinition operation = ctx.getOperationDefinition();
        boolean expanded = countFragments == GraphQLExecutionConfiguration.LimitsConfiguration.FragmentCounting.EXPANDED;

        // what a directive leaves out is not executed, so it is not measured
        Map<String, Object> variables = ctx.getCoercedVariables().toMap();
        Predicate<DirectivesContainer<?>> included = node ->
                CONDITIONAL_NODES.shouldInclude(node, variables, ctx.getGraphQLSchema(), ctx.getGraphQLContext());

        // what has no limit is measured only for the listeners
        Integer depth = maxDepth == null && listeners.isEmpty() ? null
                : UnweightedMeasure.depth(ctx.getFragmentsByName(), included, expanded).of(operation.getSelectionSet());
        Integer complexity = maxComplexity == null && listeners.isEmpty() ? null
                : measureComplexity(ctx, operation, included, expanded);
        return new GraphQLProtectionMeasurement(
                operation.getName(),
                operation.getOperation(),
                depth,
                maxDepth,
                exceeds(depth, maxDepth),
                observeOnlyDepth,
                complexity,
                maxComplexity,
                exceeds(complexity, maxComplexity),
                observeOnlyComplexity);
    }

    private static boolean exceeds(@Nullable Integer value, @Nullable Integer limit) {
        return value != null && limit != null && value > limit;
    }

    private static void report(GraphQLProtectionListener listener,
                               GraphQLProtectionMeasurement measurement,
                               ExecutionInput executionInput) {
        try {
            listener.onMeasured(measurement, executionInput);
        } catch (RuntimeException e) {
            LOG.warn("GraphQLProtectionListener {} failed for operation '{}'",
                    listener.getClass().getName(), measurement.operationName(), e);
        }
    }

    private static void exceeded(String what, GraphQLProtectionMeasurement measurement, boolean observeOnly,
                                 @Nullable Integer value, @Nullable Integer limit) {
        if (!observeOnly) {
            throw new AbortExecutionException("maximum query " + what + " exceeded " + value + " > " + limit);
        }
        LOG.info("GraphQL operation '{}' ({}) exceeded max {} ({} > {}) [observe-only]",
                measurement.operationName(), measurement.operationType(), what, value, limit);
    }

    private int measureComplexity(ExecutionContext ctx,
                                  OperationDefinition operation,
                                  Predicate<DirectivesContainer<?>> included,
                                  boolean expanded) {
        if (complexityCalculator == null) {
            return UnweightedMeasure.complexity(ctx.getFragmentsByName(), included, expanded).of(operation.getSelectionSet());
        }
        GraphQLSchema schema = ctx.getGraphQLSchema();
        GraphQLObjectType rootType = switch (operation.getOperation()) {
            case QUERY -> schema.getQueryType();
            case MUTATION -> schema.getMutationType();
            case SUBSCRIPTION -> schema.getSubscriptionType();
        };
        if (rootType == null) {
            return 0;
        }
        return new WeightedComplexity(ctx, included, expanded, complexityCalculator).measure(rootType, operation.getSelectionSet());
    }
}
