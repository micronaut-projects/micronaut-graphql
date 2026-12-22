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
import graphql.language.EnumValueDefinition;
import graphql.schema.idl.TypeDefinitionRegistry;
import io.micronaut.graphql.annotation.GraphQLName;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.EnumConstantElement;
import io.micronaut.inject.ast.EnumElement;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Checks the Java enums of a module against the enums of the schema, and binds the values of the
 * schema's enums to their constants.
 *
 * @since 6.0.0
 */
final class EnumBindings {

    private final TypeDefinitionRegistry registry;
    private final Set<String> externalEnumValues;
    private final Problems problems;
    private final Set<String> checkedEnums;
    /**
     * The Java constant that each schema enum value this module binds is bound to, as
     * {@code Enum.VALUE=CONSTANT}, renamed or not, which the runtime and the modules that depend
     * on this one read.
     */
    private final Set<String> enumValues;
    /**
     * For each schema enum, the Java constant each of its values is bound to, with what binds it.
     */
    private final Map<String, Map<String, List<EnumBinding>>> enumConstants;

    /**
     * @param registry           the types of the schema
     * @param externalEnumValues the Java constants that the Java enums of the dependencies bind
     *                           schema enum values to, as {@code Enum.VALUE=CONSTANT}
     * @param problems           where the mismatches are recorded
     */
    EnumBindings(TypeDefinitionRegistry registry, Set<String> externalEnumValues, Problems problems) {
        this(registry, externalEnumValues, problems, new HashSet<>(), new LinkedHashSet<>(), new HashMap<>());
    }

    private EnumBindings(TypeDefinitionRegistry registry, Set<String> externalEnumValues, Problems problems, Set<String> checkedEnums,
                         Set<String> enumValues, Map<String, Map<String, List<EnumBinding>>> enumConstants) {
        this.registry = registry;
        this.externalEnumValues = externalEnumValues;
        this.problems = problems;
        this.checkedEnums = checkedEnums;
        this.enumValues = enumValues;
        this.enumConstants = enumConstants;
    }

    /**
     * @return a copy with what the checks have recorded so far, for checks that may be undone
     */
    EnumBindings copy() {
        Map<String, Map<String, List<EnumBinding>>> constants = new HashMap<>();
        enumConstants.forEach((enumName, bindings) -> {
            Map<String, List<EnumBinding>> copy = new HashMap<>();
            bindings.forEach((value, bound) -> copy.put(value, new ArrayList<>(bound)));
            constants.put(enumName, copy);
        });
        return new EnumBindings(registry, externalEnumValues, problems, new HashSet<>(checkedEnums), new LinkedHashSet<>(enumValues), constants);
    }

    /**
     * @return the enum values and their Java constant names, as
     * {@code Enum.VALUE=CONSTANT} lines
     */
    Set<String> enumValues() {
        return enumValues;
    }

    /**
     * Checks a Java type that an enum of the schema is bound to.
     *
     * @param enumType the enum of the schema
     * @param type     the Java type
     * @param usage    where it is used
     */
    void checkEnum(EnumTypeDefinition enumType, ClassElement type, Usage usage) {
        if (type.getName().equals("java.lang.String")) {
            return;
        }
        if (!type.isEnum()) {
            problems.fail(usage, " is the enum " + enumType.getName() + " in the schema, but " + type.getName() + " is not an enum");
            return;
        }
        if (!(type instanceof EnumElement enumElement) || !checkedEnums.add(enumType.getName() + "|" + type.getName())) {
            return;
        }
        Map<String, EnumValueDefinition> schemaValues = new LinkedHashMap<>();
        for (EnumValueDefinition value : enumValues(enumType.getName())) {
            schemaValues.put(value.getName(), value);
        }
        Set<String> javaValues = new HashSet<>();
        for (EnumConstantElement constant : enumElement.elements()) {
            javaValues.add(checkConstant(constant, enumElement, enumType, schemaValues));
        }
        for (EnumValueDefinition value : schemaValues.values()) {
            if (!javaValues.contains(value.getName())) {
                problems.fail("The enum " + enumType.getName() + " has the value " + value.getName() + ", which " + type.getName()
                        + " has no constant for", type, value);
            }
        }
    }

    /**
     * Binds the enum value that a constant is named for to the constant.
     *
     * @return the name of the value
     */
    private String checkConstant(EnumConstantElement constant, EnumElement type, EnumTypeDefinition enumType,
                                 Map<String, EnumValueDefinition> schemaValues) {
        String name = constant.stringValue(GraphQLName.class).filter(s -> !s.isEmpty()).orElse(constant.getName());
        EnumValueDefinition schemaValue = schemaValues.get(name);
        EnumBinding bound = new EnumBinding(constant.getName(), type.getSimpleName() + "." + constant.getName());
        EnumBinding conflict = bind(enumType.getName(), name, bound);
        if (conflict != null) {
            // the runtime converts an enum value to a single constant name for every Java enum
            problems.fail("The value " + name + " of the enum " + enumType.getName() + " is bound to " + conflict.boundBy()
                    + " and to " + bound.boundBy() + ". Java enums bound to the same schema enum must use the same constant"
                    + " name for each value, in this module and the modules it depends on", constant,
                    schemaValue != null ? schemaValue : enumType);
        }
        if (schemaValue == null) {
            problems.fail("The constant " + constant.getName() + " of " + type.getName() + " is not a value of the enum "
                    + enumType.getName(), constant, enumType);
        }
        return name;
    }

    /**
     * @return the first binding of the value to another constant, if any
     */
    private @Nullable EnumBinding bind(String enumName, String value, EnumBinding bound) {
        List<EnumBinding> bindings = enumConstants(enumName).computeIfAbsent(value, name -> new ArrayList<>());
        // every binding is checked, those of all the dependencies included, so that the
        // order of the classpath does not decide whether a conflict is found
        EnumBinding conflict = bindings.stream()
                .filter(previous -> !previous.constant().equals(bound.constant()))
                .findFirst()
                .orElse(null);
        if (bindings.stream().noneMatch(previous -> previous.constant().equals(bound.constant()))) {
            bindings.add(bound);
        }
        enumValues.add(enumName + "." + value + "=" + bound.constant());
        return conflict;
    }

    /**
     * The constants that the values of a schema enum are bound to, starting with those of the
     * Java enums of the modules on the classpath.
     */
    private Map<String, List<EnumBinding>> enumConstants(String enumName) {
        return enumConstants.computeIfAbsent(enumName, name -> {
            Map<String, List<EnumBinding>> constants = new HashMap<>();
            String prefix = name + ".";
            for (String line : externalEnumValues) {
                int equals = line.indexOf('=');
                if (line.startsWith(prefix) && equals > prefix.length()) {
                    String constant = line.substring(equals + 1);
                    List<EnumBinding> bindings = constants.computeIfAbsent(line.substring(prefix.length(), equals), value -> new ArrayList<>());
                    // each constant that a dependency binds the value to, not only the first found
                    if (bindings.stream().noneMatch(binding -> binding.constant().equals(constant))) {
                        bindings.add(new EnumBinding(constant, "the constant " + constant + " of a Java enum of a dependency"));
                    }
                }
            }
            return constants;
        });
    }

    private List<EnumValueDefinition> enumValues(String typeName) {
        List<EnumValueDefinition> values = new ArrayList<>();
        Optional.ofNullable(registry.getTypeOrNull(typeName, EnumTypeDefinition.class))
                .ifPresent(definition -> values.addAll(definition.getEnumValueDefinitions()));
        registry.enumTypeExtensions().getOrDefault(typeName, List.of())
                .forEach(extension -> values.addAll(extension.getEnumValueDefinitions()));
        return values;
    }

    /**
     * The Java constant a schema enum value is bound to.
     *
     * @param constant the name of the constant
     * @param boundBy  what binds it, for messages
     */
    private record EnumBinding(String constant, String boundBy) {
    }
}
