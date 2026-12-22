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

import io.micronaut.graphql.annotation.GraphQLDirective;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Reports the invalid {@link GraphQLDirective} annotations. The generator reads the directives of an
 * element for each GraphQL type and field it maps the element to, such as an output and an input type,
 * or each use of a scalar: each annotation is reported once.
 *
 * @since 6.0.0
 */
final class InvalidDirectives {

    private final VisitorContext context;
    private final Set<Reported> reported = new HashSet<>();

    /**
     * @param context the visitor context
     */
    InvalidDirectives(VisitorContext context) {
        this.context = context;
    }

    /**
     * @param text    the text of the annotation
     * @param problem what is wrong with it, if known
     * @param element the element that has the annotation
     */
    void report(String text, @Nullable String problem, Element element) {
        Element annotated = element instanceof PropertyElement property ? annotatedElement(property, text) : element;
        if (reported.add(new Reported(text, site(annotated)))) {
            context.fail("Invalid @GraphQLDirective '" + text + "': " + problem, annotated);
        }
    }

    /**
     * The constructor parameter that gives a property its annotation: that of a record component, or
     * of a property of a Kotlin data class, see {@link JavaTypes#beanProperties(ClassElement)}. The
     * accessor of the component is not in the source, so the compiler could give no line for it.
     */
    private static Element annotatedElement(PropertyElement property, String text) {
        return property.getDeclaringType().getPrimaryConstructor().stream()
                .flatMap(constructor -> Arrays.stream(constructor.getParameters()))
                .filter(parameter -> parameter.getName().equals(property.getName()) && texts(parameter).anyMatch(text::equals))
                .map(Element.class::cast)
                .findFirst()
                .orElse(property);
    }

    private static Stream<String> texts(ParameterElement parameter) {
        return parameter.getAnnotationValuesByType(GraphQLDirective.class).stream().map(SchemaFormatting::text);
    }

    /**
     * What identifies an element, which each use of its class can describe with another object.
     */
    private static Object site(Element element) {
        if (element instanceof ClassElement type) {
            return type.getName();
        }
        if (element instanceof PropertyElement property) {
            return property.getDeclaringType().getName() + "." + property.getName();
        }
        return element.getNativeType();
    }

    /**
     * An annotation that has been reported.
     *
     * @param text the text of the annotation
     * @param site what identifies its element
     */
    private record Reported(String text, Object site) {
    }
}
