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

import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.graphql.annotation.GraphQLDeprecated;
import io.micronaut.graphql.annotation.GraphQLDirective;
import io.micronaut.inject.ast.Element;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Renders GraphQL SDL descriptions, deprecation directives, and custom schema directives for
 * {@link SchemaGenerator}.
 *
 * @since 6.0.0
 */
final class SchemaFormatting {

    private static final String KOTLIN_DEPRECATED = "kotlin.Deprecated";

    private SchemaFormatting() {
    }

    /**
     * @param description the description, if any
     * @param indent      the indentation of the definition it describes
     * @return the description as a block string on lines of its own, before the definition: on
     * one line if it has one, and otherwise with each of its lines indented as the definition
     */
    static String description(@Nullable String description, String indent) {
        if (description == null) {
            return "";
        }
        String text = description.replace("\"\"\"", "\\\"\"\"");
        // a description that ends with a quote would run into the closing quotes on its line, and
        // one that ends with a backslash would escape them
        if (!text.contains("\n") && !text.endsWith("\"") && !text.endsWith("\\")) {
            return indent + "\"\"\"" + text + "\"\"\"\n";
        }
        StringBuilder block = new StringBuilder(indent).append("\"\"\"\n");
        text.lines().forEach(line -> block.append(line.isBlank() ? "" : indent + line).append('\n'));
        return block.append(indent).append("\"\"\"\n").toString();
    }

    /**
     * @param description the description, if any
     * @return the description as a string before the definition of an argument or input field, on
     * its line
     */
    static String inlineDescription(@Nullable String description) {
        return description == null ? "" : quote(description) + " ";
    }

    static String quote(String text) {
        StringBuilder quoted = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            switch (c) {
                case '"' -> quoted.append("\\\"");
                case '\\' -> quoted.append("\\\\");
                case '\n' -> quoted.append("\\n");
                case '\r' -> quoted.append("\\r");
                case '\t' -> quoted.append("\\t");
                default -> quoted.append(c);
            }
        }
        return quoted.append('"').toString();
    }

    /**
     * @param element         an element of the schema
     * @param javadocReason   the reason that the {@code @deprecated} tag of its documentation comment
     *                        gives, which {@link Deprecated} has none of its own for, if any
     * @return the {@code @deprecated} directive of the element, with the reason of
     * {@code @GraphQLDeprecated} or of Kotlin's {@code @Deprecated}, if it is deprecated
     */
    static String deprecated(Element element, @Nullable String javadocReason) {
        if (element.hasAnnotation(GraphQLDeprecated.class)) {
            String reason = element.stringValue(GraphQLDeprecated.class).orElse("").trim();
            return reason.isEmpty() ? " @deprecated" : " @deprecated(reason: " + quote(reason) + ")";
        }
        if (element.hasAnnotation(KOTLIN_DEPRECATED)) {
            String message = element.stringValue(KOTLIN_DEPRECATED, "message").orElse("").trim();
            return message.isEmpty() ? " @deprecated" : " @deprecated(reason: " + quote(message) + ")";
        }
        if (!element.hasAnnotation(Deprecated.class)) {
            return "";
        }
        return javadocReason == null ? " @deprecated" : " @deprecated(reason: " + quote(javadocReason) + ")";
    }

    static String directives(Element element) {
        List<AnnotationValue<GraphQLDirective>> values = element.getAnnotationValuesByType(GraphQLDirective.class);
        if (values.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (AnnotationValue<GraphQLDirective> value : values) {
            String text = value.stringValue().orElse("").trim();
            if (!text.isEmpty()) {
                sb.append(' ').append(text.startsWith("@") ? text : "@" + text);
            }
        }
        return sb.toString();
    }
}
