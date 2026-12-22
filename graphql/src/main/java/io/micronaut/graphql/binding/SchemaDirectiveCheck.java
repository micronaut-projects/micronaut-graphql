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
package io.micronaut.graphql.binding;

import graphql.language.Directive;
import graphql.language.DirectivesContainer;
import graphql.language.EnumTypeDefinition;
import graphql.language.EnumValueDefinition;
import graphql.language.FieldDefinition;
import graphql.language.InputObjectTypeDefinition;
import graphql.language.InputValueDefinition;
import graphql.language.InterfaceTypeDefinition;
import graphql.language.ObjectTypeDefinition;
import graphql.language.SchemaDefinition;
import graphql.language.SchemaExtensionDefinition;
import graphql.language.TypeDefinition;
import graphql.schema.idl.NoopWiringFactory;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.TypeDefinitionRegistry;
import io.micronaut.context.exceptions.ConfigurationException;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Verifies at startup that every non-built-in directive applied in the GraphQL schema either has
 * a registered {@link graphql.schema.idl.SchemaDirectiveWiring} or is explicitly declared inert
 * via {@code graphql.schema.inert-directives}.
 */
final class SchemaDirectiveCheck {

    static final Set<String> BUILT_IN_DIRECTIVES = Set.of("deprecated", "specifiedBy", "oneOf", "skip", "include");

    private SchemaDirectiveCheck() {
    }

    /**
     * Checks all applied directives in {@code registry} against {@code runtimeWiring} and
     * {@code inertDirectives}.
     *
     * @param registry        the merged type definition registry
     * @param runtimeWiring   the runtime wiring after all configurers have run
     * @param inertDirectives directive names explicitly allowed to have no wiring
     */
    static void check(TypeDefinitionRegistry registry, RuntimeWiring runtimeWiring, Set<String> inertDirectives) {
        if (!runtimeWiring.getDirectiveWiring().isEmpty()
                || !(runtimeWiring.getWiringFactory() instanceof NoopWiringFactory)) {
            // A global SchemaDirectiveWiring or custom WiringFactory may handle directives dynamically.
            return;
        }
        Set<String> wired = runtimeWiring.getRegisteredDirectiveWiring().keySet();
        Map<String, Set<String>> unwired = new TreeMap<>();
        registry.schemaDefinition().ifPresent(def -> collectSchemaDirectives(def, wired, inertDirectives, unwired));
        for (SchemaExtensionDefinition extension : registry.getSchemaExtensionDefinitions()) {
            collectSchemaDirectives(extension, wired, inertDirectives, unwired);
        }
        collectTypes(registry.types().values(), wired, inertDirectives, unwired);
        collectTypes(registry.scalars().values(), wired, inertDirectives, unwired);
        collectExtensionMap(registry.objectTypeExtensions(), wired, inertDirectives, unwired);
        collectExtensionMap(registry.interfaceTypeExtensions(), wired, inertDirectives, unwired);
        collectExtensionMap(registry.unionTypeExtensions(), wired, inertDirectives, unwired);
        collectExtensionMap(registry.enumTypeExtensions(), wired, inertDirectives, unwired);
        collectExtensionMap(registry.inputObjectTypeExtensions(), wired, inertDirectives, unwired);
        collectExtensionMap(registry.scalarTypeExtensions(), wired, inertDirectives, unwired);
        if (!unwired.isEmpty()) {
            String details = unwired.entrySet().stream()
                    .map(entry -> "@" + entry.getKey() + " (" + String.join(", ", entry.getValue()) + ")")
                    .collect(Collectors.joining("; "));
            throw new ConfigurationException("The GraphQL schema applies directives that have no SchemaDirectiveWiring registered: "
                    + details + ". Register a SchemaDirectiveWiring with a RuntimeWiringConfigurer, list metadata-only directives under "
                    + GraphQLSchemaConfiguration.PREFIX + ".inert-directives, or disable this check with "
                    + GraphQLSchemaConfiguration.PREFIX + ".check-unwired-directives=false");
        }
    }

    private static void collectSchemaDirectives(SchemaDefinition definition,
                                                Set<String> wired,
                                                Set<String> inertDirectives,
                                                Map<String, Set<String>> unwired) {
        collectDirectives(definition, "schema", wired, inertDirectives, unwired);
    }

    private static void collectExtensionMap(Map<String, ? extends List<? extends TypeDefinition>> extensions,
                                            Set<String> wired,
                                            Set<String> inertDirectives,
                                            Map<String, Set<String>> unwired) {
        for (List<? extends TypeDefinition> list : extensions.values()) {
            collectTypes(list, wired, inertDirectives, unwired);
        }
    }

    private static void collectTypes(Collection<? extends TypeDefinition> types,
                                     Set<String> wired,
                                     Set<String> inertDirectives,
                                     Map<String, Set<String>> unwired) {
        for (TypeDefinition<?> type : types) {
            String typeName = type.getName();
            collectDirectives(type, typeName, wired, inertDirectives, unwired);
            if (type instanceof ObjectTypeDefinition object) {
                collectFields(typeName, object.getFieldDefinitions(), wired, inertDirectives, unwired);
            } else if (type instanceof InterfaceTypeDefinition iface) {
                collectFields(typeName, iface.getFieldDefinitions(), wired, inertDirectives, unwired);
            } else if (type instanceof InputObjectTypeDefinition input) {
                for (InputValueDefinition field : input.getInputValueDefinitions()) {
                    collectDirectives(field, typeName + "." + field.getName(), wired, inertDirectives, unwired);
                }
            } else if (type instanceof EnumTypeDefinition enumType) {
                for (EnumValueDefinition value : enumType.getEnumValueDefinitions()) {
                    collectDirectives(value, typeName + "." + value.getName(), wired, inertDirectives, unwired);
                }
            }
        }
    }

    private static void collectFields(String typeName,
                                      List<FieldDefinition> fields,
                                      Set<String> wired,
                                      Set<String> inertDirectives,
                                      Map<String, Set<String>> unwired) {
        for (FieldDefinition field : fields) {
            String fieldCoordinate = typeName + "." + field.getName();
            collectDirectives(field, fieldCoordinate, wired, inertDirectives, unwired);
            for (InputValueDefinition arg : field.getInputValueDefinitions()) {
                collectDirectives(arg, fieldCoordinate + "(" + arg.getName() + ")", wired, inertDirectives, unwired);
            }
        }
    }

    private static void collectDirectives(DirectivesContainer<?> container,
                                          String coordinate,
                                          Set<String> wired,
                                          Set<String> inertDirectives,
                                          Map<String, Set<String>> unwired) {
        for (Directive directive : container.getDirectives()) {
            String name = directive.getName();
            if (!BUILT_IN_DIRECTIVES.contains(name) && !wired.contains(name) && !inertDirectives.contains(name)) {
                unwired.computeIfAbsent(name, ignored -> new TreeSet<>()).add(coordinate);
            }
        }
    }
}
