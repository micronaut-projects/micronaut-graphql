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
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.ast.PropertyElementQuery;
import io.micronaut.inject.visitor.TypeElementQuery;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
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

    private static final String ENVIRONMENT = "graphql.schema.DataFetchingEnvironment";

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
        if (hierarchy.stream().anyMatch(type -> hasHiddenMembers(type, context))) {
            return;
        }
        Set<String> typeAccess = new HashSet<>();
        for (ClassElement current : hierarchy) {
            typeAccess.addAll(access(current.getAnnotationMetadata()));
        }
        if (!access(element.getAnnotationMetadata()).containsAll(typeAccess)) {
            return;
        }
        Map<String, Set<String>> declaredAccess = new HashMap<>();
        Set<String> restricted = index(hierarchy, declaredAccess, context);
        // as the introspection is written
        PropertyElementQuery properties = PropertyElementQuery.of(element)
                .ignoreSettersWithDifferingType(element.booleanValue(JavaTypes.INTROSPECTED, "ignoreSettersWithDifferingType").orElse(true));
        for (PropertyElement property : element.getBeanProperties(properties)) {
            if (!isOfRead(property, context)) {
                return;
            }
            Set<String> carried = access(property.getAnnotationMetadata());
            Set<String> getters = new HashSet<>(getters(property.getName()));
            // a type may set another prefix
            property.getReadMethod().ifPresent(method -> getters.add(method.getName()));
            for (String getter : getters) {
                if (!carried.containsAll(declaredAccess.getOrDefault(getter, Set.of()))) {
                    return;
                }
            }
            restricted.removeIf(name -> !Collections.disjoint(getters, getters(name)));
        }
        // it is not known which property the others are of: a class file may not have the name of a
        // parameter, and Groovy names the field of a trait after it, too
        if (restricted.isEmpty()) {
            element.annotate(GraphQLAccessChecked.class);
        }
    }

    /**
     * @return whether the access annotations that an introspection has for a property are those of what it
     * reads, a getter or the field beside it, or a field, and the other elements of the property have none or
     * the same: it has those of the setter for the property, too, and of a getter that it does not call, so that
     * the fetcher looks for what these replace
     */
    private static boolean isOfRead(PropertyElement property, VisitorContext context) {
        AnnotationMetadata carried = property.getAnnotationMetadata();
        if (access(carried).isEmpty()) {
            return true;
        }
        Map<String, List<String>> rules = rules(read(property, context));
        return rules(carried).equals(rules) && !hasSeveral(carried)
                && Stream.concat(property.getWriteMethod().stream().map(MethodElement::getMethodAnnotationMetadata),
                        property.getField().stream().map(FieldElement::getAnnotationMetadata))
                        .map(IntrospectedAccessVisitor::rules).allMatch(found -> found.isEmpty() || found.equals(rules));
    }

    /**
     * @return the annotations of what the introspection reads: those of the getter, or else of the field
     * beside it, which is not that of a superclass whose getter it overrides, or those of the field
     */
    private static AnnotationMetadata read(PropertyElement property, VisitorContext context) {
        // none if the introspection reads the field
        Optional<MethodElement> getter = property.getReadMethod();
        return getter.filter(method -> context.getLanguage() != VisitorContext.Language.GROOVY || isDeclared(method))
                .<AnnotationMetadata>map(MethodElement::getMethodAnnotationMetadata)
                .filter(metadata -> !access(metadata).isEmpty())
                .or(() -> property.getField()
                        .filter(field -> getter.isEmpty() || getter.get().getDeclaringType().getName().equals(field.getDeclaringType().getName()))
                        .map(FieldElement::getAnnotationMetadata))
                .orElse(AnnotationMetadata.EMPTY_METADATA);
    }

    /**
     * @return whether a class has a method in its source: one that Groovy generates has the annotations of the
     * whole property, those of its setter, too
     */
    private static boolean isDeclared(MethodElement method) {
        return !method.getDeclaringType().getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared().named(method.getName())).isEmpty();
    }

    /**
     * @return whether more than one annotation of the application has the same access annotation, each with a value of its
     * own, as the metadata has only that of the first one: in Kotlin, a getter has those of the property and
     * of its field, too
     */
    private static boolean hasSeveral(AnnotationMetadata metadata) {
        return access(metadata).stream()
                .anyMatch(access -> !metadata.hasAnnotation(access) && metadata.getAnnotationNamesByStereotype(access).size() > 1);
    }

    /**
     * @return the values of the access annotations that the fetcher takes the rule of a property from: those
     * that are declared, or else those that are inherited
     */
    private static Map<String, List<String>> rules(AnnotationMetadata metadata) {
        AnnotationMetadata declared = metadata.getDeclaredMetadata();
        AnnotationMetadata source = access(declared).isEmpty() ? metadata : declared;
        return access(source).stream().collect(Collectors.toMap(annotation -> annotation, annotation -> List.of(source.stringValues(annotation))));
    }

    /**
     * @return whether a type has members with annotations that the compiler does not show: javac, as for
     * kapt, and Groovy those of a Kotlin class, which has the annotations of a property, and of the
     * parameters of a constructor that Kotlin hides, on a method or a constructor that Kotlin adds, and
     * Groovy those of the field of a lazy property
     */
    private static boolean hasHiddenMembers(ClassElement type, VisitorContext context) {
        return switch (context.getLanguage()) {
            case JAVA -> KaptStubs.isKotlin(type.getNativeType());
            case GROOVY -> GroovyClasses.isKotlin(type.getNativeType()) || GroovyClasses.hasLazyProperty(type.getNativeType());
            default -> false;
        };
    }

    /**
     * Collects the access annotations of the getters, the fields, the constructor parameters (for record
     * components and Kotlin properties) and the Kotlin properties declared in a hierarchy, as the fetcher
     * finds them by reflection: by the names of the methods that may read what has them.
     *
     * @return the names of the fields, parameters and Kotlin properties that have one
     */
    private static Set<String> index(Set<ClassElement> hierarchy, Map<String, Set<String>> index, VisitorContext context) {
        Set<String> names = new HashSet<>();
        for (ClassElement current : hierarchy) {
            for (MethodElement method : current.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared())) {
                if (isGetter(method.getParameters())) {
                    index.computeIfAbsent(method.getName(), name -> new HashSet<>()).addAll(access(method.getDeclaredMetadata()));
                }
            }
            members(current, context).forEach(member -> {
                Set<String> found = access(member.getDeclaredMetadata());
                if (!found.isEmpty()) {
                    names.add(member.getName());
                    for (String getter : getters(member.getName())) {
                        index.computeIfAbsent(getter, name -> new HashSet<>()).addAll(found);
                    }
                }
            });
        }
        return names;
    }

    /**
     * @return whether GraphQL Java may read a property with a method that has these parameters: none, or
     * only the environment of the field
     */
    private static boolean isGetter(ParameterElement[] parameters) {
        return parameters.length == 0
                || parameters.length == 1 && parameters[0].getType().getName().equals(ENVIRONMENT);
    }

    private static Stream<? extends Element> members(ClassElement type, VisitorContext context) {
        Stream<? extends Element> properties = context.getLanguage() == VisitorContext.Language.KOTLIN
                ? type.getEnclosedElements(ElementQuery.of(PropertyElement.class).onlyDeclared()).stream() : Stream.empty();
        return type.isInterface() ? properties : Stream.of(properties,
                type.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyDeclared()).stream(), parameters(type)).flatMap(members -> members);
    }

    /**
     * @return the parameters of every constructor of a type, as an introspection describes a creator
     * method, if there is one, rather than the constructor that may have an annotation
     */
    private static Stream<ParameterElement> parameters(ClassElement type) {
        return type.getEnclosedElements(ElementQuery.CONSTRUCTORS).stream().flatMap(constructor -> Arrays.stream(constructor.getParameters()));
    }

    /**
     * @param name the name of a property, a field or a constructor parameter
     * @return the names of the methods that may read it
     */
    private static Set<String> getters(String name) {
        String capitalized = name.isEmpty() ? name : Character.toUpperCase(name.charAt(0)) + name.substring(1);
        if (name.length() > 1 && Character.isLowerCase(name.charAt(0)) && Character.isUpperCase(name.charAt(1))) {
            // geteMail() reads the property eMail
            return Set.of("get" + capitalized, "is" + capitalized, "get" + name, "is" + name, name);
        }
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
