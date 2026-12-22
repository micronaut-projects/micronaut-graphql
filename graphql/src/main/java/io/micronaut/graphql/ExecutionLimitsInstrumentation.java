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

import graphql.ExecutionResult;
import graphql.analysis.FieldComplexityCalculator;
import graphql.analysis.FieldComplexityEnvironment;
import graphql.execution.AbortExecutionException;
import graphql.execution.CoercedVariables;
import graphql.execution.ExecutionContext;
import graphql.execution.ValuesResolver;
import graphql.execution.conditional.ConditionalNodes;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters;
import graphql.introspection.Introspection;
import graphql.language.DirectivesContainer;
import graphql.language.Field;
import graphql.language.FragmentDefinition;
import graphql.language.FragmentSpread;
import graphql.language.InlineFragment;
import graphql.language.OperationDefinition;
import graphql.language.Selection;
import graphql.language.SelectionSet;
import graphql.language.TypeName;
import graphql.schema.GraphQLCompositeType;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLFieldsContainer;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLTypeUtil;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
                                                                         InstrumentationState state) {
        ExecutionContext ctx = parameters.getExecutionContext();
        OperationDefinition operation = ctx.getOperationDefinition();
        SelectionSet selectionSet = operation.getSelectionSet();
        Map<String, FragmentDefinition> fragments = ctx.getFragmentsByName();
        boolean expanded = countFragments == GraphQLExecutionConfiguration.LimitsConfiguration.FragmentCounting.EXPANDED;

        // what a directive leaves out is not executed, so it is not measured
        Map<String, Object> variables = ctx.getCoercedVariables().toMap();
        Predicate<DirectivesContainer<?>> included = node ->
                CONDITIONAL_NODES.shouldInclude(node, variables, ctx.getGraphQLSchema(), ctx.getGraphQLContext());

        boolean measureDepth = maxDepth != null || !listeners.isEmpty();
        boolean measureComplexity = maxComplexity != null || !listeners.isEmpty();

        Integer depth = measureDepth
                ? measureDepth(selectionSet, fragments, included, expanded)
                : null;
        Integer complexity = measureComplexity
                ? measureComplexity(ctx, operation, selectionSet, fragments, included, expanded)
                : null;

        boolean depthExceeded = maxDepth != null && depth != null && depth > maxDepth;
        boolean complexityExceeded = maxComplexity != null && complexity != null && complexity > maxComplexity;

        if (!listeners.isEmpty()) {
            GraphQLProtectionMeasurement measurement = new GraphQLProtectionMeasurement(
                    operation.getName(),
                    operation.getOperation(),
                    depth,
                    maxDepth,
                    depthExceeded,
                    observeOnlyDepth,
                    complexity,
                    maxComplexity,
                    complexityExceeded,
                    observeOnlyComplexity);
            for (GraphQLProtectionListener listener : listeners) {
                try {
                    listener.onMeasured(measurement);
                } catch (RuntimeException e) {
                    LOG.warn("GraphQLProtectionListener {} failed for operation '{}'",
                            listener.getClass().getName(), operation.getName(), e);
                }
            }
        }

        if (depthExceeded) {
            if (observeOnlyDepth) {
                LOG.info("GraphQL operation '{}' ({}) exceeded max depth ({} > {}) [observe-only]",
                        operation.getName(), operation.getOperation(), depth, maxDepth);
            } else {
                throw new AbortExecutionException("maximum query depth exceeded " + depth + " > " + maxDepth);
            }
        }
        if (complexityExceeded) {
            if (observeOnlyComplexity) {
                LOG.info("GraphQL operation '{}' ({}) exceeded max complexity ({} > {}) [observe-only]",
                        operation.getName(), operation.getOperation(), complexity, maxComplexity);
            } else {
                throw new AbortExecutionException("maximum query complexity exceeded " + complexity + " > " + maxComplexity);
            }
        }
        return super.beginExecuteOperation(parameters, state);
    }

    private int measureDepth(SelectionSet selectionSet,
                             Map<String, FragmentDefinition> fragments,
                             Predicate<DirectivesContainer<?>> included,
                             boolean expanded) {
        return depthOf(selectionSet, fragments, included, expanded,
                expanded ? new HashMap<>() : null,
                new HashSet<>());
    }

    private static int depthOf(@Nullable SelectionSet selectionSet,
                               Map<String, FragmentDefinition> fragments,
                               Predicate<DirectivesContainer<?>> included,
                               boolean expanded,
                               @Nullable Map<String, Integer> memo,
                               Set<String> visited) {
        if (selectionSet == null) {
            return 0;
        }
        int max = 0;
        for (Selection<?> selection : selectionSet.getSelections()) {
            if (selection instanceof DirectivesContainer<?> node && !included.test(node)) {
                continue;
            }
            int current;
            if (selection instanceof Field field) {
                int child = depthOf(field.getSelectionSet(), fragments, included, expanded, memo, visited);
                current = satAdd(1, child);
            } else if (selection instanceof InlineFragment inlineFragment) {
                current = depthOf(inlineFragment.getSelectionSet(), fragments, included, expanded, memo, visited);
            } else if (selection instanceof FragmentSpread spread) {
                String name = spread.getName();
                if (expanded) {
                    Integer cached = memo != null ? memo.get(name) : null;
                    if (cached != null) {
                        current = cached;
                    } else if (visited.add(name)) {
                        try {
                            FragmentDefinition fragment = fragments.get(name);
                            current = fragment != null
                                    ? depthOf(fragment.getSelectionSet(), fragments, included, true, memo, visited)
                                    : 0;
                            if (memo != null) {
                                memo.put(name, current);
                            }
                        } finally {
                            visited.remove(name);
                        }
                    } else {
                        current = 0;
                    }
                } else if (visited.add(name)) {
                    FragmentDefinition fragment = fragments.get(name);
                    current = fragment != null
                            ? depthOf(fragment.getSelectionSet(), fragments, included, false, null, visited)
                            : 0;
                } else {
                    current = 0;
                }
            } else {
                current = 0;
            }
            if (current > max) {
                max = current;
            }
        }
        return max;
    }

    private int measureComplexity(ExecutionContext ctx,
                                  OperationDefinition operation,
                                  SelectionSet selectionSet,
                                  Map<String, FragmentDefinition> fragments,
                                  Predicate<DirectivesContainer<?>> included,
                                  boolean expanded) {
        if (complexityCalculator == null) {
            long total = unweightedComplexity(selectionSet, fragments, included, expanded,
                    expanded ? new HashMap<>() : null,
                    new HashSet<>());
            return clamp(total);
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
        long total = weightedComplexity(ctx, schema, ctx.getCoercedVariables(), rootType, null, selectionSet, fragments,
                included, expanded, expanded ? new HashMap<>() : null, new HashSet<>());
        return clamp(total);
    }

    static long unweightedComplexity(@Nullable SelectionSet selectionSet,
                                             Map<String, FragmentDefinition> fragments,
                                             Predicate<DirectivesContainer<?>> included,
                                             boolean expanded,
                                             @Nullable Map<String, Long> memo,
                                             Set<String> visited) {
        if (selectionSet == null) {
            return 0L;
        }
        long total = 0L;
        for (Selection<?> selection : selectionSet.getSelections()) {
            if (selection instanceof DirectivesContainer<?> node && !included.test(node)) {
                continue;
            }
            long cost;
            if (selection instanceof Field field) {
                long children = unweightedComplexity(field.getSelectionSet(), fragments, included, expanded, memo, visited);
                cost = satAdd(1L, children);
            } else if (selection instanceof InlineFragment inlineFragment) {
                cost = unweightedComplexity(inlineFragment.getSelectionSet(), fragments, included, expanded, memo, visited);
            } else if (selection instanceof FragmentSpread spread) {
                String name = spread.getName();
                if (expanded) {
                    Long cached = memo != null ? memo.get(name) : null;
                    if (cached != null) {
                        cost = cached;
                    } else if (visited.add(name)) {
                        try {
                            FragmentDefinition fragment = fragments.get(name);
                            cost = fragment != null
                                    ? unweightedComplexity(fragment.getSelectionSet(), fragments, included, true, memo, visited)
                                    : 0L;
                            if (memo != null) {
                                memo.put(name, cost);
                            }
                        } finally {
                            visited.remove(name);
                        }
                    } else {
                        cost = 0L;
                    }
                } else if (visited.add(name)) {
                    FragmentDefinition fragment = fragments.get(name);
                    cost = fragment != null
                            ? unweightedComplexity(fragment.getSelectionSet(), fragments, included, false, null, visited)
                            : 0L;
                } else {
                    cost = 0L;
                }
            } else {
                cost = 0L;
            }
            total = satAdd(total, cost);
        }
        return total;
    }

    @SuppressWarnings("checkstyle:ParameterNumber")
    private long weightedComplexity(ExecutionContext ctx,
                                    GraphQLSchema schema,
                                    CoercedVariables variables,
                                    GraphQLCompositeType parentType,
                                    @Nullable FieldComplexityEnvironment parentEnv,
                                    @Nullable SelectionSet selectionSet,
                                    Map<String, FragmentDefinition> fragments,
                                    Predicate<DirectivesContainer<?>> included,
                                    boolean expanded,
                                    @Nullable Map<String, Long> memo,
                                    Set<String> visited) {
        if (selectionSet == null) {
            return 0L;
        }
        long total = 0L;
        for (Selection<?> selection : selectionSet.getSelections()) {
            if (selection instanceof DirectivesContainer<?> node && !included.test(node)) {
                continue;
            }
            long cost;
            if (selection instanceof Field field) {
                GraphQLFieldDefinition fieldDef = resolveFieldDefinition(parentType, field.getName());
                if (fieldDef == null) {
                    continue;
                }
                // also without arguments in the document, for the defaults of the schema
                Map<String, Object> args = fieldDef.getArguments().isEmpty()
                        ? Map.of()
                        : ValuesResolver.getArgumentValues(schema.getCodeRegistry(), fieldDef.getArguments(),
                                field.getArguments(), variables, ctx.getGraphQLContext(), ctx.getLocale());
                FieldComplexityEnvironment env = new FieldComplexityEnvironment(field, fieldDef, parentType, args, parentEnv);
                long children = 0L;
                if (field.getSelectionSet() != null) {
                    GraphQLType unwrapped = GraphQLTypeUtil.unwrapAll(fieldDef.getType());
                    if (unwrapped instanceof GraphQLCompositeType childParent) {
                        children = weightedComplexity(ctx, schema, variables, childParent, env,
                                field.getSelectionSet(), fragments, included, expanded, memo, visited);
                    }
                }
                cost = Math.max(0L, complexityCalculator.calculate(env, clamp(children)));
            } else if (selection instanceof InlineFragment inlineFragment) {
                GraphQLCompositeType targetType = resolveFragmentType(schema, inlineFragment.getTypeCondition(), parentType);
                cost = weightedComplexity(ctx, schema, variables, targetType, parentEnv,
                        inlineFragment.getSelectionSet(), fragments, included, expanded, memo, visited);
            } else if (selection instanceof FragmentSpread spread) {
                String name = spread.getName();
                FragmentDefinition fragment = fragments.get(name);
                if (fragment == null) {
                    continue;
                }
                GraphQLCompositeType targetType = resolveFragmentType(schema, fragment.getTypeCondition(), parentType);
                if (expanded) {
                    String memoKey = name + ":" + targetType.getName();
                    Long cached = memo != null ? memo.get(memoKey) : null;
                    if (cached != null) {
                        cost = cached;
                    } else if (visited.add(name)) {
                        try {
                            cost = weightedComplexity(ctx, schema, variables, targetType, parentEnv,
                                    fragment.getSelectionSet(), fragments, included, true, memo, visited);
                            if (memo != null) {
                                memo.put(memoKey, cost);
                            }
                        } finally {
                            visited.remove(name);
                        }
                    } else {
                        cost = 0L;
                    }
                } else if (visited.add(name)) {
                    cost = weightedComplexity(ctx, schema, variables, targetType, parentEnv,
                            fragment.getSelectionSet(), fragments, included, false, null, visited);
                } else {
                    cost = 0L;
                }
            } else {
                cost = 0L;
            }
            total = satAdd(total, cost);
        }
        return total;
    }

    private static @Nullable GraphQLFieldDefinition resolveFieldDefinition(GraphQLCompositeType parentType, String name) {
        if (Introspection.TypeNameMetaFieldDef.getName().equals(name)) {
            return Introspection.TypeNameMetaFieldDef;
        }
        if (Introspection.SchemaMetaFieldDef.getName().equals(name)) {
            return Introspection.SchemaMetaFieldDef;
        }
        if (Introspection.TypeMetaFieldDef.getName().equals(name)) {
            return Introspection.TypeMetaFieldDef;
        }
        if (parentType instanceof GraphQLFieldsContainer container) {
            return container.getFieldDefinition(name);
        }
        return null;
    }

    private static GraphQLCompositeType resolveFragmentType(GraphQLSchema schema,
                                                              @Nullable TypeName typeCondition,
                                                              GraphQLCompositeType fallback) {
        if (typeCondition == null) {
            return fallback;
        }
        GraphQLType type = schema.getType(typeCondition.getName());
        return type instanceof GraphQLCompositeType composite ? composite : fallback;
    }

    private static int satAdd(int a, int b) {
        long sum = (long) a + b;
        return sum > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) sum;
    }

    private static long satAdd(long a, long b) {
        long sum = a + b;
        if (sum < 0 || sum > Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        return sum;
    }

    private static int clamp(long value) {
        if (value <= 0L) {
            return 0;
        }
        return value >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) value;
    }
}
