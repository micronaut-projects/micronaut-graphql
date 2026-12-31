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
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.visitor.TypeElementQuery;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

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
        if (hierarchy.stream().anyMatch(type -> isKotlinOfAnotherCompiler(type, context))) {
            return;
        }
        Set<String> typeAccess = new HashSet<>();
        for (ClassElement current : hierarchy) {
            typeAccess.addAll(access(current.getAnnotationMetadata()));
        }
        if (!access(element.getAnnotationMetadata()).containsAll(typeAccess)) {
            return;
        }
        Map<String, Set<String>> declaredAccess = index(hierarchy, context);
        for (PropertyElement property : element.getBeanProperties()) {
            Set<String> carried = access(property.getAnnotationMetadata());
            for (String getter : getters(property.getName())) {
                if (!carried.containsAll(declaredAccess.getOrDefault(getter, Set.of()))) {
                    return;
                }
            }
        }
        element.annotate(GraphQLAccessChecked.class);
    }

    /**
     * @return whether javac, as for kapt, or Groovy sees a Kotlin class, of which they have no
     * annotation that Kotlin gives to a method or a constructor that it adds: those of a property, and
     * of the parameters of a constructor that it hides
     */
    private static boolean isKotlinOfAnotherCompiler(ClassElement type, VisitorContext context) {
        return switch (context.getLanguage()) {
            case JAVA -> KaptStubs.isKotlin(type.getNativeType());
            case GROOVY -> GroovyClasses.isKotlin(type.getNativeType());
            default -> false;
        };
    }

    /**
     * @return the access annotations of the methods without parameters, the fields, the constructor
     * parameters (for record components and Kotlin properties) and the Kotlin properties declared in a
     * hierarchy, as the fetcher finds them by reflection: by the names of the methods that may read what
     * has them
     */
    private static Map<String, Set<String>> index(Set<ClassElement> hierarchy, VisitorContext context) {
        Map<String, Set<String>> index = new HashMap<>();
        for (ClassElement current : hierarchy) {
            for (MethodElement method : current.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared())) {
                if (method.getParameters().length == 0) {
                    index.computeIfAbsent(method.getName(), name -> new HashSet<>()).addAll(access(method.getDeclaredMetadata()));
                }
            }
            if (context.getLanguage() == VisitorContext.Language.KOTLIN) {
                current.getEnclosedElements(ElementQuery.of(PropertyElement.class).onlyDeclared()).forEach(property -> add(index, property));
            }
            if (!current.isInterface()) {
                current.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyDeclared()).forEach(field -> add(index, field));
                parameters(current).forEach(parameter -> add(index, parameter));
            }
        }
        return index;
    }

    /**
     * @return the parameters of every constructor of a type, as an introspection describes a creator
     * method, if there is one, rather than the constructor that may have an annotation
     */
    private static Stream<ParameterElement> parameters(ClassElement type) {
        return type.getEnclosedElements(ElementQuery.CONSTRUCTORS).stream().flatMap(constructor -> Arrays.stream(constructor.getParameters()));
    }

    private static void add(Map<String, Set<String>> index, Element element) {
        Set<String> found = access(element.getDeclaredMetadata());
        if (!found.isEmpty()) {
            for (String getter : getters(element.getName())) {
                index.computeIfAbsent(getter, name -> new HashSet<>()).addAll(found);
            }
        }
    }

    /**
     * @param name the name of a property, a field or a constructor parameter
     * @return the names of the methods that may read it
     */
    private static Set<String> getters(String name) {
        String capitalized = name.isEmpty() ? name : Character.toUpperCase(name.charAt(0)) + name.substring(1);
        return Set.of("get" + capitalized, "is" + capitalized, name);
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
