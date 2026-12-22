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

import graphql.language.EnumTypeDefinition;
import graphql.language.FieldDefinition;
import graphql.language.InputObjectTypeDefinition;
import graphql.language.InterfaceTypeDefinition;
import graphql.language.Node;
import graphql.language.ObjectTypeDefinition;
import graphql.language.ObjectTypeExtensionDefinition;
import graphql.language.ScalarTypeDefinition;
import graphql.language.SourceLocation;
import graphql.language.TypeDefinition;
import graphql.language.UnionTypeDefinition;
import graphql.parser.MultiSourceReader;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;
import graphql.schema.idl.errors.SchemaProblem;
import graphql.schema.validation.InvalidSchemaException;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Parses the SDL files of a module and of the modules it depends on, and merges them into one
 * schema, which it checks to be valid.
 *
 * @since 6.0.0
 */
final class SchemaMerger {

    /**
     * How the messages about the merged schema start.
     */
    private static final String INVALID = "The GraphQL schema is invalid: ";

    private final SchemaFiles files;
    private final Problems problems;
    private final Map<String, List<FieldDefinition>> addedFields = new TreeMap<>();

    /**
     * @param files    the SDL files
     * @param problems where the errors of the schema are recorded
     */
    SchemaMerger(SchemaFiles files, Problems problems) {
        this.files = files;
        this.problems = problems;
    }

    /**
     * @return the types of the schema, or {@code null} if it is invalid, which has been recorded
     */
    @Nullable TypeDefinitionRegistry parse() {
        TypeDefinitionRegistry parsed = new TypeDefinitionRegistry();
        SchemaParser parser = new SchemaParser();
        List<TypeDefinitionRegistry> parsedFiles = new ArrayList<>();
        for (SchemaFiles.Fragment file : files.allFiles()) {
            try {
                // named after the file, so that the locations of its definitions and errors name it
                parsedFiles.add(parser.parse(MultiSourceReader.newMultiSourceReader().string(file.content(), file.path()).build()));
            } catch (SchemaProblem e) {
                problems.fail(e.getErrors(), "The GraphQL schema file " + file.path()
                        + (file.module().equals(SchemaFiles.THIS_MODULE) ? "" : " of " + file.module()) + " is invalid: ");
                return null;
            }
        }
        if (!checkModules(files.allFiles(), parsedFiles)) {
            return null;
        }
        collectAddedFields(files.allFiles(), parsedFiles);
        for (TypeDefinitionRegistry file : parsedFiles) {
            try {
                parsed.merge(file);
            } catch (SchemaProblem e) {
                problems.fail(e.getErrors(), INVALID);
                return null;
            }
        }
        try {
            new SchemaGenerator().makeExecutableSchema(parsed, RuntimeWiring.MOCKED_WIRING);
        } catch (SchemaProblem e) {
            problems.fail(e.getErrors(), INVALID);
            return null;
        } catch (InvalidSchemaException e) {
            // the rules of the built schema, such as that a default value suits its type, which have no SDL location
            problems.fail(INVALID + e.getMessage(), null);
            return null;
        }
        return parsed;
    }

    /**
     * @return the fields that the SDL files of this module, once parsed, add to the object types
     * that its dependencies define, by the name of the type
     */
    Map<String, List<FieldDefinition>> addedFields() {
        return addedFields;
    }

    private void collectAddedFields(List<SchemaFiles.Fragment> fragments, List<TypeDefinitionRegistry> registries) {
        Set<String> ownTypes = new HashSet<>();
        List<ObjectTypeExtensionDefinition> extensions = new ArrayList<>();
        for (int i = 0; i < fragments.size(); i++) {
            if (fragments.get(i).module().equals(SchemaFiles.THIS_MODULE)) {
                ownTypes.addAll(registries.get(i).types().keySet());
                registries.get(i).objectTypeExtensions().values().forEach(extensions::addAll);
            }
        }
        for (ObjectTypeExtensionDefinition extension : extensions) {
            if (!ownTypes.contains(extension.getName())) {
                addedFields.computeIfAbsent(extension.getName(), type -> new ArrayList<>()).addAll(extension.getFieldDefinitions());
            }
        }
    }

    /**
     * Checks that no two modules define the same type, schema definition or field. Each module is
     * compiled apart, so a type that two modules define is checked against neither: one defines it,
     * and the others extend it.
     *
     * @return whether the modules are compatible
     */
    private boolean checkModules(List<SchemaFiles.Fragment> fragments, List<TypeDefinitionRegistry> registries) {
        Map<String, Definition> types = new HashMap<>();
        Map<String, Definition> fields = new HashMap<>();
        Definition schemaDefinition = null;
        boolean compatible = true;
        for (int i = 0; i < fragments.size(); i++) {
            SchemaFiles.Fragment fragment = fragments.get(i);
            TypeDefinitionRegistry file = registries.get(i);
            if (file.schemaDefinition().isPresent()) {
                Definition definition = new Definition(fragment, file.schemaDefinition().get());
                compatible &= checkSchemaDefinition(schemaDefinition, definition);
                schemaDefinition = definition;
            }
            for (TypeDefinition<?> type : file.types().values()) {
                compatible &= checkModule(types, type.getName(), new Definition(fragment, type), "type " + type.getName(),
                        ". Define each type in one module, and add to it in the others with 'extend " + kind(type) + "'");
                compatible &= checkFields(fields, type, fragment);
            }
            for (TypeDefinition<?> scalar : customScalars(file)) {
                compatible &= checkModule(types, scalar.getName(), new Definition(fragment, scalar), "scalar " + scalar.getName(),
                        ". Declare each scalar in one module");
            }
            for (TypeDefinition<?> extension : extensions(file)) {
                compatible &= checkFields(fields, extension, fragment);
            }
        }
        return compatible;
    }

    private boolean checkSchemaDefinition(@Nullable Definition previous, Definition definition) {
        if (previous != null && !previous.fragment().module().equals(definition.fragment().module())) {
            problems.fail("The GraphQL schema definition is declared both by " + where(previous) + " and by " + where(definition)
                    + ". Declare it in one module, and add operation types in the others with 'extend schema'", null,
                    definition.node());
            return false;
        }
        return true;
    }

    private boolean checkFields(Map<String, Definition> fields, TypeDefinition<?> type, SchemaFiles.Fragment fragment) {
        List<FieldDefinition> definitions = type instanceof ObjectTypeDefinition object ? object.getFieldDefinitions()
                : type instanceof InterfaceTypeDefinition object ? object.getFieldDefinitions() : List.of();
        boolean compatible = true;
        for (FieldDefinition field : definitions) {
            String coordinate = type.getName() + "." + field.getName();
            compatible &= checkModule(fields, coordinate, new Definition(fragment, field), "field " + coordinate,
                    ". Define each field in one module");
        }
        return compatible;
    }

    private boolean checkModule(Map<String, Definition> defined, String name, Definition definition, String what, String advice) {
        Definition previous = defined.putIfAbsent(name, definition);
        if (previous != null && !previous.fragment().module().equals(definition.fragment().module())) {
            problems.fail("The GraphQL " + what + " is defined both by " + where(previous) + " and by " + where(definition) + advice, null,
                    definition.node());
            return false;
        }
        return true;
    }

    /**
     * @return the scalars that an SDL file declares, without those that GraphQL Java adds to every
     * file
     */
    private static List<ScalarTypeDefinition> customScalars(TypeDefinitionRegistry file) {
        return file.scalars().values().stream()
                .filter(scalar -> !SchemaValidator.BUILT_IN_SCALARS.contains(scalar.getName()) && scalar.getSourceLocation() != null)
                .toList();
    }

    /**
     * @return the extensions of object types, then of interface types, that an SDL file declares
     */
    private static List<TypeDefinition<?>> extensions(TypeDefinitionRegistry file) {
        List<TypeDefinition<?>> extensions = new ArrayList<>();
        file.objectTypeExtensions().values().forEach(extensions::addAll);
        file.interfaceTypeExtensions().values().forEach(extensions::addAll);
        return extensions;
    }

    /**
     * @return the module that has the definition, and where it is, as {@code path:line:column}
     */
    private static String where(Definition definition) {
        SourceLocation location = definition.node().getSourceLocation();
        String path = definition.fragment().path();
        return definition.fragment().module() + ", in " + path
                + (location != null && location.getLine() > 0 ? ":" + location.getLine() + ":" + location.getColumn() : "");
    }

    private static String kind(TypeDefinition<?> type) {
        return switch (type) {
            case InterfaceTypeDefinition ignored -> "interface";
            case UnionTypeDefinition ignored -> "union";
            case EnumTypeDefinition ignored -> "enum";
            case InputObjectTypeDefinition ignored -> "input";
            default -> "type";
        };
    }

    /**
     * An SDL definition of a module, for messages.
     *
     * @param fragment the SDL file that has it
     * @param node     the definition
     */
    private record Definition(SchemaFiles.Fragment fragment, Node<?> node) {
    }
}
