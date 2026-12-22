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

import graphql.language.AstPrinter;
import graphql.language.Definition;
import graphql.language.Document;
import graphql.language.FieldDefinition;
import graphql.language.ObjectTypeDefinition;
import graphql.language.OperationTypeDefinition;
import graphql.language.SchemaDefinition;
import graphql.language.TypeDefinition;
import graphql.language.TypeKind;
import graphql.language.TypeName;
import graphql.language.Value;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLFieldsContainer;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLNamedType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLTypeUtil;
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
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Compares a schema with a baseline using GraphQL Java's {@link SchemaDiff}, which follows the types
 * reachable from the root operation types and knows that tightening nullability breaks inputs (a nullable
 * argument becoming non-null) while loosening it breaks outputs (a non-null field becoming nullable).
 * {@link SchemaDiff} does not follow an interface to the types that implement it, which a client selects with
 * fragments, nor does it take the default values of new or changed inputs into account, or {@code @oneOf}: this
 * class compares those.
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
        SchemaDiffSet diffSet = SchemaDiffSet.diffSetFromSdl(baseline, current);
        Comparison comparison = new Comparison(baseline, current);
        new SchemaDiff().diffSchema(diffSet, comparison);
        for (Set<String> types = comparison.remainingImplementations(); !types.isEmpty(); types = comparison.remainingImplementations()) {
            comparison.compared.addAll(types);
            new SchemaDiff().diffSchema(returning(diffSet, types), comparison);
        }
        comparison.compareInputObjects();
        List<SchemaChange> sorted = new ArrayList<>(comparison.changes);
        sorted.sort(ORDER);
        return new SchemaDiffReport(baselineName, List.copyOf(sorted));
    }

    /**
     * The schemas of a diff set with a query type that has a field for each of the given types, so that
     * {@link SchemaDiff} compares those.
     */
    private static SchemaDiffSet returning(SchemaDiffSet diffSet, Set<String> types) {
        Document baseline = diffSet.getOldSchemaDefinitionDoc();
        Document current = diffSet.getNewSchemaDefinitionDoc();
        Set<String> taken = new HashSet<>();
        for (Document document : List.of(baseline, current)) {
            document.getDefinitionsOfType(TypeDefinition.class).forEach(type -> taken.add(type.getName()));
        }
        String root = "Implementations";
        while (taken.contains(root)) {
            root = root + "_";
        }
        ObjectTypeDefinition.Builder query = ObjectTypeDefinition.newObjectTypeDefinition().name(root);
        types.forEach(type -> query.fieldDefinition(FieldDefinition.newFieldDefinition().name(type).type(new TypeName(type)).build()));
        List<Definition> added = List.of(query.build(), SchemaDefinition.newSchemaDefinition()
            .operationTypeDefinition(OperationTypeDefinition.newOperationTypeDefinition().name("query").typeName(new TypeName(root)).build())
            .build());
        return SchemaDiffSet.diffSetFromSdl(withQuery(baseline, added), withQuery(current, added));
    }

    private static String withQuery(Document document, List<Definition> added) {
        List<Definition> definitions = new ArrayList<>(added);
        document.getDefinitions().stream().filter(definition -> !(definition instanceof SchemaDefinition)).forEach(definitions::add);
        return AstPrinter.printAst(Document.newDocument().definitions(definitions).build());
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
        } else if (category == DiffCategory.STRICTER && member != null) {
            String added = addedInputWithDefault(event, baseline, current, typeName, member);
            if (added != null) {
                return new SchemaChange(ChangeSeverity.SAFE, DiffCategory.ADDITION.name(), typeName, member, added);
            }
        } else if (category == DiffCategory.DIFFERENT && member != null) {
            GraphQLArgument argument = argument(current, typeName, member, event.getComponents().get(0));
            if (argument != null && GraphQLTypeUtil.isNonNull(argument.getType()) && !argument.hasSetDefaultValue()) {
                return new SchemaChange(ChangeSeverity.BREAKING, DiffCategory.STRICTER.name(), typeName, member,
                    "The new API removed the default value of the argument '" + argument.getName() + "' of field '"
                        + typeName + "." + member + "', which is now required");
            }
        }
        return new SchemaChange(severity, category.name(), typeName, member, message);
    }

    /**
     * @return the message of an event that takes a new argument or input field for required, although it has a
     * default value, or {@code null} for another event
     */
    private static @Nullable String addedInputWithDefault(DiffEvent event, GraphQLSchema baseline, GraphQLSchema current,
                                                          String typeName, String member) {
        if (current.getType(typeName) instanceof GraphQLInputObjectType input) {
            GraphQLInputObjectField field = input.getFieldDefinition(member);
            return field != null && field.hasSetDefaultValue()
                && baseline.getType(typeName) instanceof GraphQLInputObjectType old && old.getFieldDefinition(member) == null
                ? "The new API adds the input field '" + typeName + "." + member + "' with a default value" : null;
        }
        if (event.getComponents().size() != 1) {
            // the type of an argument changed: the components are its types
            return null;
        }
        GraphQLArgument argument = argument(current, typeName, member, event.getComponents().get(0));
        return argument != null && argument.hasSetDefaultValue()
            ? "The new API adds the argument '" + argument.getName() + "' of field '" + typeName + "." + member + "' with a default value"
            : null;
    }

    private static @Nullable GraphQLArgument argument(GraphQLSchema schema, String typeName, String fieldName, String argument) {
        GraphQLFieldDefinition field = field(schema, typeName, fieldName);
        return field == null ? null : field.getArgument(argument);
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

    /**
     * Collects the changes {@link SchemaDiff} reports, and the types it compared.
     */
    private static final class Comparison implements DifferenceReporter {

        private final GraphQLSchema baseline;
        private final GraphQLSchema current;
        private final Set<SchemaChange> changes = new LinkedHashSet<>();
        private final Set<String> compared = new HashSet<>();
        // the interfaces that a field returns: an object of any type that implements one may be returned
        private final Set<String> returnedInterfaces = new HashSet<>();

        private Comparison(GraphQLSchema baseline, GraphQLSchema current) {
            this.baseline = baseline;
            this.current = current;
        }

        @Override
        public void report(DiffEvent event) {
            SchemaChange change = toChange(event, baseline, current);
            if (change != null) {
                changes.add(change);
            } else if (event.getTypeName() != null && event.getTypeKind() != TypeKind.Operation) {
                compared.add(event.getTypeName());
                if (event.getTypeKind() == TypeKind.Interface && event.getFieldName() == null) {
                    returnedInterfaces.add(event.getTypeName());
                }
            }
        }

        @Override
        public void onEnd() {
            // nothing to flush
        }

        private Set<String> remainingImplementations() {
            Set<String> types = new TreeSet<>();
            for (String name : returnedInterfaces) {
                if (baseline.getType(name) instanceof GraphQLInterfaceType type) {
                    baseline.getImplementations(type).forEach(implementation -> types.add(implementation.getName()));
                }
            }
            types.removeAll(compared);
            return types;
        }

        private void compareInputObjects() {
            for (String name : compared) {
                if (baseline.getType(name) instanceof GraphQLInputObjectType old
                    && current.getType(name) instanceof GraphQLInputObjectType input) {
                    compareInputObject(old, input);
                }
            }
        }

        private void compareInputObject(GraphQLInputObjectType old, GraphQLInputObjectType input) {
            if (input.isOneOf() && !old.isOneOf()) {
                changes.add(new SchemaChange(ChangeSeverity.BREAKING, DiffCategory.STRICTER.name(), input.getName(), null,
                    "The new API made the input type '" + input.getName() + "' a @oneOf type, which takes exactly one field"));
            }
            for (GraphQLInputObjectField oldField : old.getFieldDefinitions()) {
                GraphQLInputObjectField field = input.getFieldDefinition(oldField.getName());
                if (field == null || Objects.equals(defaultValue(oldField), defaultValue(field))) {
                    continue;
                }
                String coordinate = input.getName() + "." + field.getName();
                if (GraphQLTypeUtil.isNonNull(field.getType()) && !field.hasSetDefaultValue()) {
                    changes.add(new SchemaChange(ChangeSeverity.BREAKING, DiffCategory.STRICTER.name(), input.getName(), field.getName(),
                        "The new API removed the default value of the input field '" + coordinate + "', which is now required"));
                } else {
                    changes.add(new SchemaChange(ChangeSeverity.DANGEROUS, DiffCategory.DIFFERENT.name(), input.getName(), field.getName(),
                        "The new API changed the default value of the input field '" + coordinate + "'"));
                }
            }
        }

        private static @Nullable Object defaultValue(GraphQLInputObjectField field) {
            Object value = field.getInputFieldDefaultValue().getValue();
            return value instanceof Value<?> literal ? AstPrinter.printAstCompact(literal) : value;
        }
    }
}
