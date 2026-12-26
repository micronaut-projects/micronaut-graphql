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

import graphql.language.Argument;
import graphql.language.Definition;
import graphql.language.Description;
import graphql.language.Directive;
import graphql.language.ScalarTypeDefinition;
import graphql.language.StringValue;
import graphql.parser.Parser;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.graphql.annotation.GraphQLDeprecated;
import io.micronaut.graphql.annotation.GraphQLDirective;
import io.micronaut.inject.ast.Element;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Builds GraphQL AST descriptions, deprecation directives, and custom schema directives for
 * {@link SchemaGenerator}.
 *
 * @since 6.0.0
 */
final class SchemaFormatting {

    private static final String KOTLIN_DEPRECATED = "kotlin.Deprecated";

    private SchemaFormatting() {
    }

    /**
     * A description, see {@link Descriptions}. One of a single line is printed as an escaped
     * string, and one of several lines as a block string, which {@link SchemaPrinter} writes on
     * lines of its own, escaped, so that no text can end it early.
     *
     * @param text the text of the description, if any
     * @return the description, if any
     */
    static @Nullable Description description(@Nullable String text) {
        return text == null ? null : new Description(text, null, text.contains("\n"));
    }

    /**
     * The directives of a field, an argument, an input field or an enum value: those that
     * {@code @GraphQLDirective} names, and {@code @deprecated} for an element that is deprecated.
     */
    static List<Directive> directives(Element element, InvalidDirectives invalid) {
        return directives(element, invalid, null);
    }

    /**
     * @param element       an element of the schema
     * @param invalid       reports the directives that are invalid
     * @param javadocReason the reason that the {@code @deprecated} tag of its documentation comment
     *                      gives, which {@link Deprecated} has none of its own for, if any
     * @return the directives of the element, as {@link #directives(Element, InvalidDirectives)}
     */
    static List<Directive> directives(Element element, InvalidDirectives invalid, @Nullable String javadocReason) {
        List<Directive> directives = new ArrayList<>();
        Directive deprecated = deprecatedDirective(element, javadocReason);
        if (deprecated != null) {
            directives.add(deprecated);
        }
        directives.addAll(declaredDirectives(element, invalid));
        return directives;
    }

    /**
     * The directives of a type: those that {@code @GraphQLDirective} names. A deprecated Java
     * type gives no {@code @deprecated}, which GraphQL allows only on fields, arguments, input
     * fields and enum values.
     */
    static List<Directive> typeDirectives(Element type, InvalidDirectives invalid) {
        return declaredDirectives(type, invalid);
    }

    /**
     * @param directive a directive
     * @return its text, without the white space around it
     */
    static String text(AnnotationValue<GraphQLDirective> directive) {
        return directive.stringValue().orElse("").trim();
    }

    private static List<Directive> declaredDirectives(Element element, InvalidDirectives invalid) {
        List<Directive> directives = new ArrayList<>();
        for (AnnotationValue<GraphQLDirective> value : element.getAnnotationValuesByType(GraphQLDirective.class)) {
            String text = text(value);
            if (text.isEmpty()) {
                continue;
            }
            String normalized = text.startsWith("@") ? text : "@" + text;
            List<Definition> definitions;
            try {
                definitions = Parser.parse("scalar _ " + normalized).getDefinitions();
            } catch (RuntimeException e) {
                invalid.report(text, e.getMessage(), element);
                continue;
            }
            if (definitions.size() != 1 || !(definitions.get(0) instanceof ScalarTypeDefinition scalar)) {
                // text after the directives, such as "tag scalar Extra", parses as further definitions
                invalid.report(text, "it may contain only directives", element);
                continue;
            }
            directives.addAll(scalar.getDirectives());
        }
        return directives;
    }

    private static @Nullable Directive deprecatedDirective(Element element, @Nullable String javadocReason) {
        String reason = null;
        if (element.hasAnnotation(GraphQLDeprecated.class)) {
            reason = element.stringValue(GraphQLDeprecated.class).orElse("").trim();
        } else if (element.hasAnnotation(KOTLIN_DEPRECATED)) {
            reason = element.stringValue(KOTLIN_DEPRECATED, "message").orElse("").trim();
        } else if (element.hasAnnotation(Deprecated.class)) {
            reason = javadocReason;
        } else {
            return null;
        }
        Directive.Builder builder = Directive.newDirective().name("deprecated");
        if (reason != null && !reason.isEmpty()) {
            builder.argument(Argument.newArgument("reason", StringValue.newStringValue(reason).build()).build());
        }
        return builder.build();
    }
}
