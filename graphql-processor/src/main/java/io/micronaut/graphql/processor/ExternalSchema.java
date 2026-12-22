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

import graphql.language.ObjectTypeDefinition;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;
import graphql.schema.idl.errors.SchemaProblem;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * What the SDL files of the classpath define, which the schema that {@link SchemaGenerator}
 * generates extends rather than defines again.
 *
 * @since 6.0.0
 */
final class ExternalSchema {

    private static final Map<String, String> DEFAULT_ROOT_TYPES = Map.of(
            "query", "Query", "mutation", "Mutation", "subscription", "Subscription");

    private final Set<String> types = new HashSet<>();
    private final Set<String> directives = new HashSet<>();
    private final Map<String, Set<String>> fields = new HashMap<>();
    private final Map<String, String> rootTypes = new HashMap<>(DEFAULT_ROOT_TYPES);
    private final Set<String> addedOperations = new HashSet<>();

    /**
     * @param files the SDL files of the module and its classpath
     */
    ExternalSchema(SchemaFiles files) {
        TypeDefinitionRegistry registry = parse(files);
        types.addAll(registry.types().keySet());
        types.addAll(registry.scalars().keySet());
        directives.addAll(registry.getDirectiveDefinitions().keySet());
        registry.types().values().forEach(type -> {
            if (type instanceof ObjectTypeDefinition object) {
                addFields(object);
            }
        });
        registry.objectTypeExtensions().values().forEach(extensions -> extensions.forEach(this::addFields));
        Map<String, String> declaredRoots = SchemaValidator.rootTypes(registry);
        rootTypes.putAll(declaredRoots);
        if (registry.schemaDefinition().isPresent()) {
            addedOperations.addAll(DEFAULT_ROOT_TYPES.keySet());
            addedOperations.removeAll(declaredRoots.keySet());
        }
    }

    private static TypeDefinitionRegistry parse(SchemaFiles files) {
        TypeDefinitionRegistry registry = new TypeDefinitionRegistry();
        SchemaParser parser = new SchemaParser();
        for (SchemaFiles.Fragment fragment : files.externalFiles()) {
            try {
                registry.merge(parser.parse(fragment.content()));
            } catch (SchemaProblem e) {
                // reported by the schema validator
            }
        }
        return registry;
    }

    private void addFields(ObjectTypeDefinition type) {
        Set<String> names = fields.computeIfAbsent(type.getName(), name -> new HashSet<>());
        type.getFieldDefinitions().forEach(field -> names.add(field.getName()));
    }

    /**
     * @param name the name of a type
     * @return whether a dependency defines it, as a scalar or any other type
     */
    boolean definesType(String name) {
        return types.contains(name);
    }

    /**
     * @param name the name of a directive
     * @return whether a dependency defines it
     */
    boolean definesDirective(String name) {
        return directives.contains(name);
    }

    /**
     * @param typeName  the name of a type
     * @param fieldName the name of a field
     * @return whether a dependency declares the field, which a local resolver then binds to
     */
    boolean declaresField(String typeName, String fieldName) {
        return fields.getOrDefault(typeName, Set.of()).contains(fieldName);
    }

    /**
     * @return the root type of each operation, by the name of the operation: the one that the
     * schema of the dependencies gives it, or else the default
     */
    Map<String, String> rootTypes() {
        return rootTypes;
    }

    /**
     * @param operation the name of an operation that the module resolves fields of
     * @return whether the module adds its root type to a dependency's explicit schema definition,
     * which leaves the operation out, so that an {@code extend schema} definition must name it
     */
    boolean isAddedOperation(String operation) {
        return addedOperations.contains(operation);
    }
}
