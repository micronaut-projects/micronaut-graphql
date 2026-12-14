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
import io.micronaut.graphql.annotation.GraphQLDescription;
import io.micronaut.graphql.annotation.GraphQLDirective;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.visitor.VisitorContext;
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
     * The description of an element, printed as an escaped string rather than a block string,
     * which the printer of GraphQL Java writes as it is, so that no text can end it early.
     */
    static @Nullable Description description(Element element) {
        return element.stringValue(GraphQLDescription.class).map(text -> new Description(text, null, false)).orElse(null);
    }

    /**
     * The description of a constructor parameter, or else of the record component or property
     * of the same name.
     */
    static @Nullable Description description(ParameterElement parameter, ClassElement type, String name) {
        Description description = description((Element) parameter);
        if (description != null) {
            return description;
        }
        // the parameter was looked at already: the plain properties suffice, without merging the
        // annotations of the constructor's parameters into each of them again
        for (PropertyElement property : type.getBeanProperties()) {
            if (property.getName().equals(name)) {
                return description(property);
            }
        }
        return null;
    }

    /**
     * The directives of a field, an argument, an input field or an enum value: those that
     * {@code @GraphQLDirective} names, and {@code @deprecated} for an element that is deprecated.
     */
    static List<Directive> directives(Element element, VisitorContext context) {
        List<Directive> directives = new ArrayList<>();
        Directive deprecated = deprecatedDirective(element);
        if (deprecated != null) {
            directives.add(deprecated);
        }
        directives.addAll(declaredDirectives(element, context));
        return directives;
    }

    /**
     * The directives of a type: those that {@code @GraphQLDirective} names. A deprecated Java
     * type gives no {@code @deprecated}, which GraphQL allows only on fields, arguments, input
     * fields and enum values.
     */
    static List<Directive> typeDirectives(Element type, VisitorContext context) {
        return declaredDirectives(type, context);
    }

    private static List<Directive> declaredDirectives(Element element, VisitorContext context) {
        List<Directive> directives = new ArrayList<>();
        for (AnnotationValue<GraphQLDirective> value : element.getAnnotationValuesByType(GraphQLDirective.class)) {
            String text = value.stringValue().orElse("").trim();
            if (text.isEmpty()) {
                continue;
            }
            String normalized = text.startsWith("@") ? text : "@" + text;
            List<Definition> definitions;
            try {
                definitions = Parser.parse("scalar _ " + normalized).getDefinitions();
            } catch (RuntimeException e) {
                context.fail("Invalid @GraphQLDirective '" + text + "': " + e.getMessage(), element);
                continue;
            }
            if (definitions.size() != 1 || !(definitions.get(0) instanceof ScalarTypeDefinition scalar)) {
                // text after the directives, such as "tag scalar Extra", parses as further definitions
                context.fail("Invalid @GraphQLDirective '" + text + "': it may contain only directives", element);
                continue;
            }
            directives.addAll(scalar.getDirectives());
        }
        return directives;
    }

    private static @Nullable Directive deprecatedDirective(Element element) {
        String reason = null;
        if (element.hasAnnotation(GraphQLDeprecated.class)) {
            reason = element.stringValue(GraphQLDeprecated.class).orElse("").trim();
        } else if (element.hasAnnotation(KOTLIN_DEPRECATED)) {
            reason = element.stringValue(KOTLIN_DEPRECATED, "message").orElse("").trim();
        } else if (!element.hasAnnotation(Deprecated.class)) {
            return null;
        }
        Directive.Builder builder = Directive.newDirective().name("deprecated");
        if (reason != null && !reason.isEmpty()) {
            builder.argument(Argument.newArgument("reason", StringValue.newStringValue(reason).build()).build());
        }
        return builder.build();
    }
}
