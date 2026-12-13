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
import io.micronaut.graphql.annotation.GraphQLDescription;
import io.micronaut.graphql.annotation.GraphQLDirective;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;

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

    static String description(Element element, String indent) {
        return element.stringValue(GraphQLDescription.class)
                .map(text -> indent + "\"\"\"" + text.replace("\"\"\"", "\\\"\"\"") + "\"\"\"\n")
                .orElse("");
    }

    static String inlineDescription(Element element) {
        return element.stringValue(GraphQLDescription.class).map(text -> quote(text) + " ").orElse("");
    }

    static String inlineDescription(ParameterElement parameter, ClassElement type, String name) {
        String description = inlineDescription(parameter);
        if (!description.isEmpty()) {
            return description;
        }
        for (PropertyElement property : type.getBeanProperties()) {
            if (property.getName().equals(name)) {
                return inlineDescription(property);
            }
        }
        return "";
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

    static String deprecated(Element element) {
        if (element.hasAnnotation(GraphQLDeprecated.class)) {
            String reason = element.stringValue(GraphQLDeprecated.class).orElse("").trim();
            return reason.isEmpty() ? " @deprecated" : " @deprecated(reason: " + quote(reason) + ")";
        }
        if (element.hasAnnotation(KOTLIN_DEPRECATED)) {
            String message = element.stringValue(KOTLIN_DEPRECATED, "message").orElse("").trim();
            return message.isEmpty() ? " @deprecated" : " @deprecated(reason: " + quote(message) + ")";
        }
        return element.hasAnnotation(Deprecated.class) ? " @deprecated" : "";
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
