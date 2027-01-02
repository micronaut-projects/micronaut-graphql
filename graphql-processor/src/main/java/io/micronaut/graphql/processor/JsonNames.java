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

import io.micronaut.core.naming.NameUtils;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import org.jspecify.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.UnaryOperator;

import static io.micronaut.graphql.processor.ClientOperationChecker.DESERIALIZABLE;
import static io.micronaut.graphql.processor.ClientOperationChecker.SERDEABLE;
import static io.micronaut.graphql.processor.ClientOperationChecker.SERIALIZABLE;

/**
 * The JSON names of the properties of a class that a client writes or reads: the one that
 * {@code @JsonProperty} gives a property, and otherwise the one that the naming strategy of the
 * class makes of its name.
 *
 * @since 6.0.0
 */
final class JsonNames {

    private static final String JSON_PROPERTY = "com.fasterxml.jackson.annotation.JsonProperty";
    /**
     * What the processor of Micronaut Serialization maps the annotations to that it supports,
     * such as {@code @JsonNaming}.
     */
    private static final String SERDE_CONFIG = "io.micronaut.serde.config.annotation.SerdeConfig";
    private static final Set<String> JSON_NAMING = Set.of(
        "tools.jackson.databind.annotation.JsonNaming", "com.fasterxml.jackson.databind.annotation.JsonNaming");
    private static final String NAMING = "naming";
    private static final String STRATEGIES = "io.micronaut.serde.config.naming.";

    private final @Nullable UnaryOperator<String> strategy;
    private final boolean databind;

    private JsonNames(@Nullable UnaryOperator<String> strategy, boolean databind) {
        this.strategy = strategy;
        this.databind = databind;
    }

    /**
     * @param type     a class whose values the client writes
     * @param databind whether Jackson Databind may write them, which ignores the naming strategy of
     *                 Micronaut Serialization
     * @return the names of its properties
     */
    static JsonNames written(ClassElement type, boolean databind) {
        return of(type, SERIALIZABLE, DESERIALIZABLE, databind);
    }

    /**
     * @param type     a class into which the client reads values
     * @param databind whether Jackson Databind may read them, which ignores the naming strategy of
     *                 Micronaut Serialization
     * @return the names of its properties
     */
    static JsonNames read(ClassElement type, boolean databind) {
        return of(type, DESERIALIZABLE, SERIALIZABLE, databind);
    }

    /**
     * @param type     a class into which the client reads values
     * @param databind whether Jackson Databind may read them
     * @return the names of its properties for each JSON mapper that may read them
     */
    static List<JsonNames> possible(ClassElement type, boolean databind) {
        JsonNames serde = read(type, false);
        return databind ? List.of(serde, new JsonNames(jacksonStrategy(type), false)) : List.of(serde);
    }

    /**
     * @param element a property, a parameter or an enum constant
     * @return the name that {@code @JsonProperty} gives it, or {@code null}
     */
    static @Nullable String explicit(Element element) {
        return element.stringValue(JSON_PROPERTY).filter(name -> !name.isEmpty()).orElse(null);
    }

    /**
     * @param property a property of the class
     * @param name     its name
     * @return its JSON name, or {@code null} if the naming strategy of the class is not known, or if
     * it is not known whether it applies and it makes another name
     */
    @Nullable String of(Element property, String name) {
        String explicit = explicit(property);
        if (explicit != null) {
            return explicit;
        }
        if (strategy == null) {
            return null;
        }
        String named = strategy.apply(name);
        return databind && !named.equals(name) ? null : named;
    }

    /**
     * @return what the names that are not known depend on, for a message
     */
    String unknown() {
        return strategy == null ? "a naming strategy that is not known when the application compiles"
            : "the JSON mapper: Jackson Databind, which is on the class path, does not use their naming strategy";
    }

    private static JsonNames of(ClassElement type, String direction, String otherDirection, boolean databind) {
        Set<String> strategies = new HashSet<>();
        for (String annotation : new String[] {SERDEABLE, SERIALIZABLE, DESERIALIZABLE, SERDE_CONFIG}) {
            type.stringValue(annotation, NAMING).ifPresent(strategies::add);
        }
        if (strategies.isEmpty()) {
            // an annotation of Jackson that Micronaut Serialization has not mapped is for another mapper
            return new JsonNames(jacksonStrategy(type), databind);
        }
        boolean otherDirectionOnly = type.stringValue(otherDirection, NAMING).isPresent()
            && type.stringValue(direction, NAMING).isEmpty() && type.stringValue(SERDEABLE, NAMING).isEmpty();
        if (strategies.size() > 1 || otherDirectionOnly) {
            // which one applies to this direction depends on the version of Micronaut Serialization
            return new JsonNames(null, databind);
        }
        return new JsonNames(strategy(strategies.iterator().next()), databind);
    }

    private static @Nullable UnaryOperator<String> jacksonStrategy(ClassElement type) {
        return JSON_NAMING.stream().anyMatch(type::hasAnnotation) ? null : UnaryOperator.identity();
    }

    /**
     * @param name the class name of a naming strategy
     * @return what the strategy does, if it is one of Micronaut Serialization, which is not on the class path of
     * the processor, or else {@code null}
     */
    static @Nullable UnaryOperator<String> strategy(String name) {
        return switch (name.startsWith(STRATEGIES) ? name.substring(STRATEGIES.length()) : "") {
            case "IdentityStrategy" -> UnaryOperator.identity();
            case "LowerCamelCaseStrategy" -> NameUtils::decapitalize;
            case "UpperCamelCaseStrategy" -> NameUtils::capitalize;
            case "UpperCamelCaseStrategyWithSpaces" -> JsonNames::spaced;
            case "SnakeCaseStrategy" -> property -> NameUtils.underscoreSeparate(property).toLowerCase(Locale.ROOT);
            case "KebabCaseStrategy" -> property -> NameUtils.hyphenate(property, true);
            case "LowerDotCaseStrategy" -> property -> NameUtils.hyphenate(property, true).replace('-', '.');
            case "LowerCaseStrategy" -> property -> property.toLowerCase(Locale.ROOT);
            default -> null;
        };
    }

    private static String spaced(String property) {
        StringBuilder name = new StringBuilder(property.length() + 4);
        for (String word : NameUtils.hyphenate(property).split("-")) {
            if (!word.isEmpty()) {
                name.append(name.isEmpty() ? "" : " ").append(NameUtils.capitalize(word));
            }
        }
        return name.toString();
    }
}
