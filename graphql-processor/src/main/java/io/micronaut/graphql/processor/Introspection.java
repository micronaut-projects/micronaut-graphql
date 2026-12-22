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

import io.micronaut.graphql.annotation.GraphQLName;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * How the bean introspection that a class declares for itself, if it does, reads its properties:
 * which of them, and by which names. Another class may introspect the class too, with
 * {@code @Introspected(classes = ...)}, which the processor cannot see.
 *
 * @param type     the class
 * @param present  whether the class is introspected
 * @param metadata whether the introspection has the annotation metadata of the properties: one
 *                 generated without it carries no access annotation, and the names that
 *                 {@code @GraphQLName} gives the parameters of the constructor only
 * @param includes the names in Java of the only properties it includes, or none if it includes all
 * @param excludes the names in Java of the properties it does not include
 * @since 6.0.0
 */
record Introspection(ClassElement type, boolean present, boolean metadata, Set<String> includes, Set<String> excludes) {

    /**
     * @param type a class
     * @return its introspection
     */
    static Introspection of(ClassElement type) {
        return new Introspection(type, type.hasStereotype(JavaTypes.INTROSPECTED),
                type.booleanValue(JavaTypes.INTROSPECTED, "annotationMetadata").orElse(true),
                names(type, "includes"), names(type, "excludes"));
    }

    /**
     * @return the names in Java that a member of {@code @Introspected} lists, which may list one twice
     */
    private static Set<String> names(ClassElement type, String member) {
        return Set.copyOf(List.of(type.stringValues(JavaTypes.INTROSPECTED, member)));
    }

    /**
     * @param javaName the name in Java of a property
     * @return whether the property is one of those that an introspection of the class includes
     */
    boolean includes(String javaName) {
        return !excludes.contains(javaName) && (includes.isEmpty() || includes.contains(javaName));
    }

    /**
     * @param javaName the name in Java of a property that {@code @GraphQLName} names for a field
     * @param field    the name of the field
     * @return whether the introspection reads the property by the name of the field: only if it
     * includes the property, and carries the name
     */
    boolean reads(String javaName, String field) {
        return present && (metadata || constructorNames(javaName, field)) && includes(javaName);
    }

    /**
     * @param property a property
     * @return the name that the introspection reads the property by, if it includes the property
     * and names it with {@code @GraphQLName}, of the property or, as without annotation metadata,
     * of the primary constructor's parameter of its name; otherwise {@code null}
     */
    @Nullable String introspectedName(PropertyElement property) {
        if (!includes(property.getName())) {
            return null;
        }
        if (metadata && property.hasAnnotation(GraphQLName.class)) {
            // the property's own @GraphQLName wins over its constructor parameter's, and an empty
            // one keeps its name in Java, as the fetcher reads it
            return property.stringValue(GraphQLName.class).filter(s -> !s.isEmpty()).orElse(null);
        }
        String name = constructorName(property.getName());
        return name.equals(property.getName()) ? null : name;
    }

    /**
     * @param component a component of a record
     * @param accessor  its accessor
     * @return the name that the component is read by: that of the {@code @GraphQLName} of the
     * accessor or the component, or only of the primary constructor's parameter when the
     * introspection is generated without annotation metadata
     */
    String introspectedName(FieldElement component, MethodElement accessor) {
        String name = component.getName();
        if (!present || !includes(name)) {
            // a property that its introspection does not include, or a record with no introspection,
            // is read by its name in Java, whatever it is named
            return name;
        }
        return metadata ? JavaTypes.graphQLName(accessor, JavaTypes.graphQLName(component, name)) : constructorName(name);
    }

    /**
     * @return whether the parameter of the primary constructor that a property is set by names the
     * property for a field with {@code @GraphQLName}
     */
    private boolean constructorNames(String property, String field) {
        return constructorParameters()
                .anyMatch(parameter -> parameter.getName().equals(property)
                        && parameter.stringValue(GraphQLName.class).filter(field::equals).isPresent());
    }

    /**
     * @return the {@code @GraphQLName} of the primary constructor's parameter of a name, which an
     * introspection generated without annotation metadata keeps, or else the name
     */
    private String constructorName(String name) {
        return constructorParameters()
                .filter(parameter -> parameter.getName().equals(name))
                .findFirst()
                .map(parameter -> JavaTypes.graphQLName(parameter, name))
                .orElse(name);
    }

    private Stream<ParameterElement> constructorParameters() {
        return type.getPrimaryConstructor().stream().flatMap(constructor -> Arrays.stream(constructor.getParameters()));
    }
}
