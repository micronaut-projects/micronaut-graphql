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
package io.micronaut.graphql.generator.diff;

import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLFieldsContainer;
import graphql.schema.GraphQLNamedType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLType;
import graphql.schema.diff.DiffCategory;
import graphql.schema.diff.DiffEvent;
import graphql.schema.diff.DiffLevel;
import graphql.schema.diff.SchemaDiff;
import graphql.schema.diff.SchemaDiffSet;
import graphql.schema.diff.reporting.DifferenceReporter;
import graphql.schema.idl.ScalarInfo;
import io.micronaut.graphql.generator.SchemaLoader;
import io.micronaut.graphql.generator.SourceFiles;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Compares a schema with a baseline using GraphQL Java's {@link SchemaDiff}, which follows the types
 * reachable from the root operation types and knows that tightening nullability breaks inputs (a nullable
 * argument becoming non-null) while loosening it breaks outputs (a non-null field becoming nullable).
 *
 * <p>Its events are classified as {@link ChangeSeverity#BREAKING breaking}, {@link ChangeSeverity#DANGEROUS
 * dangerous} or {@link ChangeSeverity#SAFE safe}, de-duplicated and sorted so that reports are stable.</p>
 *
 * @since 6.0.0
 */
public final class SchemaDiffer {

    private static final Comparator<SchemaChange> ORDER = Comparator.comparing(SchemaChange::severity)
        .thenComparing(SchemaChange::typeName)
        .thenComparing(change -> Objects.requireNonNullElse(change.member(), ""))
        .thenComparing(SchemaChange::message);

    private SchemaDiffer() {
    }

    /**
     * Compares the schema of SDL files with a baseline SDL file.
     *
     * @param baselineFile  the baseline SDL file
     * @param schemaSources the SDL files and directories of the current schema
     * @param baseDir       the directory to show paths relative to, or {@code null} for absolute paths
     * @return the report
     * @throws io.micronaut.graphql.generator.GraphQLSourceException if the baseline or the schema is invalid
     */
    public static SchemaDiffReport diff(Path baselineFile, Collection<Path> schemaSources, @Nullable Path baseDir) {
        GraphQLSchema baseline = SchemaLoader.loadOrFail(List.of(baselineFile), baseDir);
        String baselineName = SourceFiles.displayName(baselineFile, baseDir);
        if (SourceFiles.expand(schemaSources, SourceFiles.SCHEMA_EXTENSIONS).isEmpty()) {
            return removed(baselineName, baseline);
        }
        GraphQLSchema current = SchemaLoader.loadOrFail(schemaSources, baseDir);
        return diff(baselineName, baseline, current);
    }

    /**
     * Reports the removal of every type of the baseline, when there is no schema file left.
     */
    private static SchemaDiffReport removed(String baselineName, GraphQLSchema baseline) {
        List<SchemaChange> changes = baseline.getAllTypesAsList().stream()
            .map(GraphQLNamedType::getName)
            .filter(name -> !name.startsWith("__") && !ScalarInfo.isGraphqlSpecifiedScalar(name))
            .map(name -> new SchemaChange(ChangeSeverity.BREAKING, DiffCategory.MISSING.name(), name, null,
                "The new API has no schema files, so it is missing the type '" + name + "'"))
            .sorted(ORDER)
            .toList();
        return new SchemaDiffReport(baselineName, changes);
    }

    /**
     * Compares a schema with a baseline schema.
     *
     * @param baselineName the name of the baseline shown in the report
     * @param baseline     the baseline schema
     * @param current      the current schema
     * @return the report
     */
    public static SchemaDiffReport diff(String baselineName, GraphQLSchema baseline, GraphQLSchema current) {
        Set<SchemaChange> changes = new LinkedHashSet<>();
        new SchemaDiff().diffSchema(SchemaDiffSet.diffSetFromSdl(baseline, current), new DifferenceReporter() {
            @Override
            public void report(DiffEvent event) {
                SchemaChange change = toChange(event, baseline, current);
                if (change != null) {
                    changes.add(change);
                }
            }

            @Override
            public void onEnd() {
                // nothing to flush
            }
        });
        List<SchemaChange> sorted = new ArrayList<>(changes);
        sorted.sort(ORDER);
        return new SchemaDiffReport(baselineName, List.copyOf(sorted));
    }

    private static @Nullable SchemaChange toChange(DiffEvent event, GraphQLSchema baseline, GraphQLSchema current) {
        DiffCategory category = event.getCategory();
        if (category == null) {
            // "Examining ..." progress events
            return null;
        }
        ChangeSeverity severity = switch (event.getLevel()) {
            case BREAKING -> ChangeSeverity.BREAKING;
            case DANGEROUS -> ChangeSeverity.DANGEROUS;
            case INFO -> ChangeSeverity.SAFE;
        };
        String typeName = Objects.requireNonNullElse(event.getTypeName(), "schema");
        String member = event.getFieldName();
        String message = event.getReasonMsg();
        if (category == DiffCategory.MISSING && event.getLevel() == DiffLevel.BREAKING && member != null
            && message.contains("less arguments")) {
            String removed = removedArguments(baseline, current, typeName, member);
            if (!removed.isEmpty()) {
                message = "The new API removed the argument(s) " + removed + " of field '" + typeName + "." + member + "'";
            }
        }
        return new SchemaChange(severity, category.name(), typeName, member, message);
    }

    private static String removedArguments(GraphQLSchema baseline, GraphQLSchema current, String typeName, String fieldName) {
        GraphQLFieldDefinition oldField = field(baseline, typeName, fieldName);
        GraphQLFieldDefinition newField = field(current, typeName, fieldName);
        if (oldField == null || newField == null) {
            return "";
        }
        return oldField.getArguments().stream()
            .map(GraphQLArgument::getName)
            .filter(name -> newField.getArgument(name) == null)
            .map(name -> "'" + name + "'")
            .collect(Collectors.joining(", "));
    }

    private static @Nullable GraphQLFieldDefinition field(GraphQLSchema schema, String typeName, String fieldName) {
        GraphQLType type = schema.getType(typeName);
        return type instanceof GraphQLFieldsContainer container ? container.getFieldDefinition(fieldName) : null;
    }
}
