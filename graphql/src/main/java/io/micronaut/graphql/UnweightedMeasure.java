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

import graphql.language.DirectivesContainer;
import graphql.language.Field;
import graphql.language.FragmentDefinition;
import graphql.language.FragmentSpread;
import graphql.language.InlineFragment;
import graphql.language.Selection;
import graphql.language.SelectionSet;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.LongBinaryOperator;
import java.util.function.Predicate;

/**
 * Measures the depth of one operation, or its number of fields, which is its complexity without
 * a {@link graphql.analysis.FieldComplexityCalculator}.
 *
 * <p>With expanded fragments, a fragment is measured once and its measure reused by its other
 * spreads, so that nested fragments are measured in linear time.</p>
 */
final class UnweightedMeasure {

    private final Map<String, FragmentDefinition> fragments;
    private final Predicate<DirectivesContainer<?>> included;
    private final boolean expanded;
    private final LongBinaryOperator siblings;
    private final Map<String, Long> measured;
    private final Set<String> visited;

    private UnweightedMeasure(Map<String, FragmentDefinition> fragments,
                              Predicate<DirectivesContainer<?>> included,
                              boolean expanded,
                              LongBinaryOperator siblings) {
        this.fragments = fragments;
        this.included = included;
        this.expanded = expanded;
        this.siblings = siblings;
        // nothing is added to them without fragments, as in most documents: every request is measured
        this.measured = fragments.isEmpty() ? Map.of() : new HashMap<>();
        this.visited = fragments.isEmpty() ? Set.of() : new HashSet<>();
    }

    /**
     * @param fragments the fragments of the document, by name
     * @param included  whether a selection is executed, given its directives
     * @param expanded  whether every spread of a fragment counts, rather than the first
     * @return measures the number of fields on the longest path
     */
    static UnweightedMeasure depth(Map<String, FragmentDefinition> fragments,
                                   Predicate<DirectivesContainer<?>> included,
                                   boolean expanded) {
        return new UnweightedMeasure(fragments, included, expanded, Math::max);
    }

    /**
     * @param fragments the fragments of the document, by name
     * @param included  whether a selection is executed, given its directives
     * @param expanded  whether every spread of a fragment counts, rather than the first
     * @return measures the number of fields
     */
    static UnweightedMeasure complexity(Map<String, FragmentDefinition> fragments,
                                        Predicate<DirectivesContainer<?>> included,
                                        boolean expanded) {
        return new UnweightedMeasure(fragments, included, expanded, WeightedComplexity.Saturated::add);
    }

    /**
     * @param selectionSet the selections of the operation
     * @return the measure, at most {@link Integer#MAX_VALUE}
     */
    int of(SelectionSet selectionSet) {
        return WeightedComplexity.Saturated.clamp(measure(selectionSet));
    }

    private long measure(@Nullable SelectionSet selectionSet) {
        if (selectionSet == null) {
            return 0L;
        }
        long total = 0L;
        for (Selection<?> selection : selectionSet.getSelections()) {
            if (!(selection instanceof DirectivesContainer<?> node) || included.test(node)) {
                total = siblings.applyAsLong(total, measure(selection));
            }
        }
        return total;
    }

    private long measure(Selection<?> selection) {
        return switch (selection) {
            case Field field -> WeightedComplexity.Saturated.add(1L, measure(field.getSelectionSet()));
            case InlineFragment inlineFragment -> measure(inlineFragment.getSelectionSet());
            case FragmentSpread spread -> spread(spread.getName());
            default -> 0L;
        };
    }

    private long spread(String name) {
        Long known = measured.get(name);
        if (known != null) {
            return expanded ? known : 0L;
        }
        FragmentDefinition fragment = fragments.get(name);
        if (fragment == null || !visited.add(name)) {
            return 0L;
        }
        long measure = measure(fragment.getSelectionSet());
        measured.put(name, measure);
        return measure;
    }
}
