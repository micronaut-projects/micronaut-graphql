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

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import io.micronaut.graphql.annotation.GraphQLAccessChecked;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.visitor.TypeElementQuery;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Marks with {@link GraphQLAccessChecked} each introspected class whose introspection carries every
 * access annotation that the default property fetcher would otherwise look for by reflection: those
 * of the getters, record accessors and fields of each property, in the class, its superclasses and
 * its interfaces, and those of these types. The fetcher then reads the properties of the class from
 * its introspection alone, which a native image needs no reflection for. A class whose introspection
 * misses one, such as {@code @RolesAllowed} on an interface or on a getter of it, which a class does
 * not inherit, is not marked, and the fetcher keeps looking for it by reflection.
 *
 * <p>It runs before the visitor that writes the introspection, which carries the annotation.</p>
 *
 * @since 6.0.0
 */
@Internal
public final class IntrospectedAccessVisitor implements TypeElementVisitor<Object, Object> {

    @Override
    public TypeElementQuery query() {
        return TypeElementQuery.onlyClass();
    }

    @Override
    public VisitorKind getVisitorKind() {
        return VisitorKind.ISOLATING;
    }

    @Override
    public void visitClass(ClassElement element, VisitorContext context) {
        if (!element.hasStereotype(JavaTypes.INTROSPECTED) || element.hasDeclaredAnnotation(GraphQLAccessChecked.class)
                // an introspection generated without annotation metadata carries none
                || !element.booleanValue(JavaTypes.INTROSPECTED, "annotationMetadata").orElse(true)) {
            return;
        }
        Set<ClassElement> hierarchy = JavaTypes.hierarchy(element);
        Set<String> typeAccess = new HashSet<>();
        for (ClassElement current : hierarchy) {
            typeAccess.addAll(access(current.getAnnotationMetadata()));
        }
        if (!access(element.getAnnotationMetadata()).containsAll(typeAccess)) {
            return;
        }
        Map<String, Set<String>> methodAccess = new HashMap<>();
        Map<String, Set<String>> fieldAccess = new HashMap<>();
        Map<String, Set<String>> ctorParamAccess = new HashMap<>();
        index(hierarchy, methodAccess, fieldAccess, ctorParamAccess);
        for (PropertyElement property : element.getBeanProperties()) {
            if (!access(property.getAnnotationMetadata()).containsAll(
                    declaredAccess(methodAccess, fieldAccess, ctorParamAccess, property.getName()))) {
                return;
            }
        }
        element.annotate(GraphQLAccessChecked.class);
    }

    /**
     * Indexes, once for a type, the access annotations of the methods without parameters, the
     * fields, and the primary constructor parameters (for record components and Kotlin properties)
     * declared in its hierarchy by their names.
     */
    private static void index(Set<ClassElement> hierarchy, Map<String, Set<String>> methodAccess,
                              Map<String, Set<String>> fieldAccess, Map<String, Set<String>> ctorParamAccess) {
        for (ClassElement current : hierarchy) {
            for (MethodElement method : current.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared())) {
                if (method.getParameters().length == 0) {
                    methodAccess.computeIfAbsent(method.getName(), name -> new HashSet<>()).addAll(access(method.getDeclaredMetadata()));
                }
            }
            if (!current.isInterface()) {
                for (FieldElement field : current.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyDeclared())) {
                    fieldAccess.computeIfAbsent(field.getName(), name -> new HashSet<>()).addAll(access(field.getDeclaredMetadata()));
                }
                current.getPrimaryConstructor().ifPresent(constructor -> indexParameters(constructor, ctorParamAccess));
            }
        }
    }

    private static void indexParameters(MethodElement constructor, Map<String, Set<String>> ctorParamAccess) {
        for (ParameterElement parameter : constructor.getParameters()) {
            Set<String> found = access(parameter.getDeclaredMetadata());
            if (!found.isEmpty()) {
                ctorParamAccess.computeIfAbsent(parameter.getName(), name -> new HashSet<>()).addAll(found);
            }
        }
    }

    /**
     * @return the access annotations of the getters, record accessors, fields, and constructor
     * parameters of a property in a hierarchy, as the fetcher finds them by reflection
     */
    private static Set<String> declaredAccess(Map<String, Set<String>> methodAccess, Map<String, Set<String>> fieldAccess,
                                              Map<String, Set<String>> ctorParamAccess, String propertyName) {
        String capitalized = propertyName.isEmpty() ? propertyName
                : Character.toUpperCase(propertyName.charAt(0)) + propertyName.substring(1);
        Set<String> found = new HashSet<>();
        for (String accessor : Set.of("get" + capitalized, "is" + capitalized, propertyName)) {
            found.addAll(methodAccess.getOrDefault(accessor, Set.of()));
        }
        found.addAll(fieldAccess.getOrDefault(propertyName, Set.of()));
        found.addAll(ctorParamAccess.getOrDefault(propertyName, Set.of()));
        return found;
    }

    private static Set<String> access(AnnotationMetadata metadata) {
        Set<String> names = new HashSet<>();
        for (String annotation : JavaTypes.ACCESS_ANNOTATIONS) {
            if (metadata.hasStereotype(annotation)) {
                names.add(annotation);
            }
        }
        return names;
    }
}
