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

import graphql.GraphQLException;
import graphql.analysis.FieldComplexityCalculator;
import graphql.analysis.FieldComplexityEnvironment;
import graphql.execution.ExecutionContext;
import graphql.execution.ValuesResolver;
import graphql.introspection.Introspection;
import graphql.language.DirectivesContainer;
import graphql.language.Field;
import graphql.language.FragmentDefinition;
import graphql.language.FragmentSpread;
import graphql.language.InlineFragment;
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

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Measures the complexity of one operation with a {@link FieldComplexityCalculator}.
 *
 * <p>With expanded fragments, the cost of a fragment is measured once and reused by its other
 * spreads, so that nested fragments are measured in linear time. A calculator can look at the
 * fields around the one it weights, through
 * {@link FieldComplexityEnvironment#getParentEnvironment()}: a fragment for which it looked at
 * the fields around the spread may cost something else at another spread, and is measured again
 * there. The number of selections measured is bounded, and an operation with more is as complex
 * as can be.</p>
 */
final class WeightedComplexity {

    /**
     * The most fields and spreads that are measured, those measured again counting again: as many
     * as the fields that GraphQL Java normalizes by default.
     */
    static final int MAX_SELECTIONS = 100_000;

    /**
     * What {@link #highestRead} is while the calculator looked at no parent.
     */
    private static final int NONE = Integer.MAX_VALUE;

    private final ExecutionContext context;
    private final GraphQLSchema schema;
    private final Predicate<DirectivesContainer<?>> included;
    private final boolean expanded;
    private final FieldComplexityCalculator calculator;
    /**
     * The cost of the fragments that do not depend on the fields around them, by name and type.
     */
    private final Map<FragmentOnType, Long> costs = new HashMap<>();
    private final Set<String> visited = new HashSet<>();
    private int selections;
    /**
     * The depth of the highest field that the calculator looked at as the parent of another.
     */
    private int highestRead = NONE;

    /**
     * @param context    the context of the operation
     * @param included   whether a selection is executed, given its directives
     * @param expanded   whether every spread of a fragment counts, rather than the first
     * @param calculator the calculator
     */
    WeightedComplexity(ExecutionContext context,
                       Predicate<DirectivesContainer<?>> included,
                       boolean expanded,
                       FieldComplexityCalculator calculator) {
        this.context = context;
        this.schema = context.getGraphQLSchema();
        this.included = included;
        this.expanded = expanded;
        this.calculator = calculator;
    }

    /**
     * @param rootType     the root type of the operation
     * @param selectionSet the selections of the operation
     * @return the complexity, at most {@link Integer#MAX_VALUE}
     */
    int measure(GraphQLObjectType rootType, SelectionSet selectionSet) {
        long total = measure(rootType, null, selectionSet);
        return selections > MAX_SELECTIONS ? Integer.MAX_VALUE : Saturated.clamp(total);
    }

    private long measure(GraphQLCompositeType parentType, @Nullable Environment parent, @Nullable SelectionSet selectionSet) {
        if (selectionSet == null) {
            return 0L;
        }
        long total = 0L;
        for (Selection<?> selection : selectionSet.getSelections()) {
            if (++selections > MAX_SELECTIONS) {
                break;
            }
            if (selection instanceof DirectivesContainer<?> node && !included.test(node)) {
                continue;
            }
            long cost = 0L;
            if (selection instanceof Field field) {
                cost = field(parentType, parent, field);
            } else if (selection instanceof InlineFragment inlineFragment) {
                cost = measure(fragmentType(inlineFragment.getTypeCondition(), parentType), parent, inlineFragment.getSelectionSet());
            } else if (selection instanceof FragmentSpread spread) {
                cost = spread(parentType, parent, spread.getName());
            }
            total = Saturated.add(total, cost);
        }
        return total;
    }

    private long field(GraphQLCompositeType parentType, @Nullable Environment parent, Field field) {
        GraphQLFieldDefinition definition = fieldDefinition(parentType, field.getName());
        if (definition == null) {
            return 0L;
        }
        Map<String, Object> arguments = arguments(field, definition);
        Environment environment = new Environment(field, definition, parentType, arguments, parent);
        long children = 0L;
        if (GraphQLTypeUtil.unwrapAll(definition.getType()) instanceof GraphQLCompositeType childType) {
            children = measure(childType, environment, field.getSelectionSet());
        }
        if (arguments == null) {
            // the calculator takes the arguments for those that the schema declares. It still measures
            // the fields below: a data fetcher that does not read its arguments succeeds
            return Saturated.add(1L, children);
        }
        return Math.max(0L, calculator.calculate(environment, Saturated.clamp(children)));
    }

    /**
     * @return the arguments of a field, also without any in the document, for the defaults of the
     * schema, or {@code null} if they are not valid. A variable that has a default may still be
     * {@code null}, for an argument that is not. The field then fails when its arguments are read, and
     * the rest of the operation is executed
     */
    private @Nullable Map<String, Object> arguments(Field field, GraphQLFieldDefinition definition) {
        if (definition.getArguments().isEmpty()) {
            return Map.of();
        }
        try {
            return ValuesResolver.getArgumentValues(schema.getCodeRegistry(), definition.getArguments(),
                    field.getArguments(), context.getCoercedVariables(), context.getGraphQLContext(), context.getLocale());
        } catch (GraphQLException e) {
            return null;
        }
    }

    private long spread(GraphQLCompositeType parentType, @Nullable Environment parent, String name) {
        FragmentDefinition fragment = context.getFragmentsByName().get(name);
        if (fragment == null) {
            return 0L;
        }
        GraphQLCompositeType type = fragmentType(fragment.getTypeCondition(), parentType);
        if (!expanded) {
            return visited.add(name) ? measure(type, parent, fragment.getSelectionSet()) : 0L;
        }
        FragmentOnType key = new FragmentOnType(name, type.getName());
        Long measured = costs.get(key);
        if (measured != null) {
            return measured;
        }
        if (!visited.add(name)) {
            return 0L;
        }
        int readBefore = highestRead;
        highestRead = NONE;
        long cost = measure(type, parent, fragment.getSelectionSet());
        visited.remove(name);
        if (highestRead > depth(parent)) {
            costs.put(key, cost);
        }
        highestRead = Math.min(readBefore, highestRead);
        return cost;
    }

    /**
     * @return the depth of a field, 0 for a root field, or -1 for what is above the root fields
     */
    private static int depth(@Nullable Environment environment) {
        return environment == null ? -1 : environment.depth;
    }

    private static @Nullable GraphQLFieldDefinition fieldDefinition(GraphQLCompositeType parentType, String name) {
        if (Introspection.TypeNameMetaFieldDef.getName().equals(name)) {
            return Introspection.TypeNameMetaFieldDef;
        }
        if (Introspection.SchemaMetaFieldDef.getName().equals(name)) {
            return Introspection.SchemaMetaFieldDef;
        }
        if (Introspection.TypeMetaFieldDef.getName().equals(name)) {
            return Introspection.TypeMetaFieldDef;
        }
        return parentType instanceof GraphQLFieldsContainer container ? container.getFieldDefinition(name) : null;
    }

    private GraphQLCompositeType fragmentType(@Nullable TypeName typeCondition, GraphQLCompositeType parentType) {
        GraphQLType type = typeCondition == null ? null : schema.getType(typeCondition.getName());
        return type instanceof GraphQLCompositeType composite ? composite : parentType;
    }

    /**
     * A fragment spread in a type.
     *
     * @param fragment the name of the fragment
     * @param type     the name of the type
     */
    private record FragmentOnType(String fragment, String type) {
    }

    /**
     * What a calculator is given, which notes how far up the calculator looks. A field whose arguments
     * are not valid is given neither by itself nor as the parent of another, which then has none, as a
     * root field.
     */
    private final class Environment extends FieldComplexityEnvironment {
        private final int depth;
        private final boolean valid;

        Environment(Field field, GraphQLFieldDefinition definition, GraphQLCompositeType parentType,
                    @Nullable Map<String, Object> arguments, @Nullable Environment parent) {
            super(field, definition, parentType, arguments == null ? Map.of() : arguments, parent == null || !parent.valid ? null : parent);
            this.depth = WeightedComplexity.depth(parent) + 1;
            this.valid = arguments != null;
        }

        @Override
        public @Nullable FieldComplexityEnvironment getParentEnvironment() {
            highestRead = Math.min(highestRead, depth - 1);
            return super.getParentEnvironment();
        }
    }

    /**
     * Arithmetic that stops at {@link Integer#MAX_VALUE}, the highest complexity.
     */
    static final class Saturated {

        private Saturated() {
        }

        static long add(long a, long b) {
            long sum = a + b;
            return sum < 0 || sum > Integer.MAX_VALUE ? Integer.MAX_VALUE : sum;
        }

        static int clamp(long value) {
            return (int) Math.clamp(value, 0L, Integer.MAX_VALUE);
        }
    }
}
