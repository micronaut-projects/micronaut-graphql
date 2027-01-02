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
package io.micronaut.graphql.processor;

import graphql.GraphQLError;
import graphql.language.Node;
import graphql.language.SourceLocation;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The mismatches found between a module and its schema, reported once the whole module is
 * checked: a check that cannot finish in this round, because a type is not generated yet,
 * reports nothing.
 *
 * <p>A message about an SDL definition starts with where it is defined, as
 * {@code path:line:column: }, the path being the classpath path of the SDL file, such as
 * {@code graphql/schema.graphqls}.</p>
 *
 * @since 6.0.0
 */
final class Problems {

    private final List<Problem> found = new ArrayList<>();
    /**
     * Without repetitions, as when two uses of a generic class have the same one.
     */
    private final Set<Problem> warnings = new LinkedHashSet<>();

    /**
     * Records a mismatch.
     *
     * @param message the message
     * @param element the Java element that causes it, or {@code null} when only the SDL does
     */
    void fail(String message, @Nullable Element element) {
        found.add(new Problem(message, element));
    }

    /**
     * Records a mismatch that concerns an SDL definition, with where it is defined.
     *
     * @param message    the message
     * @param element    the Java element that causes it, or {@code null} when only the SDL does
     * @param definition the SDL definition
     */
    void fail(String message, @Nullable Element element, @Nullable Node<?> definition) {
        fail(location(definition != null ? definition.getSourceLocation() : null) + message, element);
    }

    /**
     * Records a mismatch between a Java type and the schema type that it is used for.
     *
     * @param usage    where the type is used
     * @param mismatch the message, past what messages call the usage
     */
    void fail(Usage usage, String mismatch) {
        fail(usage.what() + mismatch, usage.at(), usage.definition());
    }

    /**
     * Records the errors that GraphQL Java finds in the SDL, each with where it is. They concern
     * the SDL alone, so they are reported on no Java element.
     *
     * @param errors the errors
     * @param prefix what their messages start with
     */
    void fail(List<GraphQLError> errors, String prefix) {
        for (GraphQLError error : errors) {
            List<SourceLocation> locations = error.getLocations();
            fail(location(locations == null || locations.isEmpty() ? null : locations.get(0)) + prefix + error.getMessage(), null);
        }
    }

    /**
     * Records what explains the mismatches recorded so far, so that it is reported before them.
     *
     * @param messages the messages
     * @param element  the Java element that they concern
     */
    void explain(List<String> messages, Element element) {
        found.addAll(0, messages.stream().map(message -> new Problem(message, element)).toList());
    }

    /**
     * Records what the application may want to correct, but which does not fail the build.
     *
     * @param message    the message
     * @param element    the Java element that causes it
     * @param definition the SDL definition that it concerns, or {@code null} if none does
     */
    void warn(String message, Element element, @Nullable Node<?> definition) {
        warnings.add(new Problem(location(definition != null ? definition.getSourceLocation() : null) + message, element));
    }

    /**
     * @return how many mismatches were recorded
     */
    int size() {
        return found.size();
    }

    /**
     * Forgets the last mismatches.
     *
     * @param size how many of the first mismatches to keep
     */
    void truncate(int size) {
        found.subList(size, found.size()).clear();
    }

    /**
     * Reports the mismatches as compilation errors, and the warnings.
     *
     * @param context the visitor context
     */
    void report(VisitorContext context) {
        // each once: two uses of a generic class have the same problem
        for (Problem problem : new LinkedHashSet<>(found)) {
            context.fail(problem.message(), problem.element());
        }
        for (Problem warning : warnings) {
            context.warn(warning.message(), warning.element());
        }
    }

    /**
     * @param location where an SDL definition or error is
     * @return the location, as {@code path:line:column: }, or nothing when it is not known
     */
    private static String location(@Nullable SourceLocation location) {
        if (location == null || location.getLine() < 1) {
            return "";
        }
        String source = location.getSourceName();
        return (source != null ? source + ":" : "") + location.getLine() + ":" + location.getColumn() + ": ";
    }

    /**
     * A mismatch, and the element that causes it.
     *
     * @param message the message
     * @param element the element
     */
    private record Problem(String message, @Nullable Element element) {
    }
}
