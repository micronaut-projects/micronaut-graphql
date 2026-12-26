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
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * What the default property fetcher reads the fields of an object type from: the bean properties
 * of the class that it is bound to, and the components of a record that its bean properties lack.
 *
 * @since 6.0.0
 */
final class ReadableProperties {

    private final ClassElement type;
    private final VisitorContext context;
    private final Introspection introspection;
    /**
     * The second of two properties that {@code @GraphQLName} names for the same field, by the
     * name of the field.
     */
    private final Map<String, PropertyElement> ambiguousProperties = new HashMap<>();
    private final Map<String, PropertyElement> properties;
    private final Map<String, MethodElement> ambiguousComponents = new HashMap<>();
    /**
     * The components, found once a field has no property.
     */
    private @Nullable Map<String, MethodElement> components;
    /**
     * The properties and components with an access annotation, by the field each is named for,
     * shadowed ones too, found once for the fields that {@code @Field} methods resolve.
     */
    private @Nullable Map<String, List<Property>> restricted;

    /**
     * @param type    the class
     * @param context the visitor context
     */
    ReadableProperties(ClassElement type, VisitorContext context) {
        this.type = type;
        this.context = context;
        this.properties = properties(type, ambiguousProperties);
        this.introspection = Introspection.of(type);
    }

    /**
     * @return the class
     */
    ClassElement type() {
        return type;
    }

    /**
     * @return the introspection that the class declares for itself
     */
    Introspection introspection() {
        return introspection;
    }

    /**
     * @param field the name of a field
     * @return the property, or else the component, that is named for the field, or {@code null}
     */
    @Nullable Property named(String field) {
        PropertyElement property = properties.get(field);
        return property(property != null ? property : components().get(field));
    }

    /**
     * @param field the name of a field
     * @return a second property, or component, that {@code @GraphQLName} names for the same field
     * as the {@linkplain #named(String) first}, or {@code null}
     */
    @Nullable Property ambiguous(String field) {
        return property(properties.containsKey(field) ? ambiguousProperties.get(field) : ambiguousComponents.get(field));
    }

    /**
     * @param field the name of a field
     * @return every property and component that is named for the field and has an access
     * annotation, not only the one that the fetcher would read
     */
    List<Property> restricted(String field) {
        if (restricted == null) {
            restricted = restrictedProperties();
        }
        return restricted.getOrDefault(field, List.of());
    }

    /**
     * @param name a name in Java
     * @return the readable property that has the name, which the fetcher reads by that name
     * without bean introspection, or {@code null}
     */
    @Nullable PropertyElement javaProperty(String name) {
        for (PropertyElement property : JavaTypes.beanProperties(type)) {
            if (property.getName().equals(name) && isReadable(property)) {
                return property;
            }
        }
        return null;
    }

    /**
     * @param name a name in Java
     * @return the accessor of the component of a record that has the name, which the fetcher
     * reads by that name without bean introspection, unless it is ignored for output or the
     * introspection of the record names it for another field; or {@code null}
     */
    @Nullable MethodElement recordAccessor(String name) {
        if (!type.isRecord()) {
            return null;
        }
        for (FieldElement component : type.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyInstance().onlyDeclared().named(name))) {
            MethodElement accessor = accessor(component).orElse(null);
            if (accessor != null && introspection.introspectedName(component, accessor).equals(name)) {
                return accessor;
            }
        }
        return null;
    }

    private @Nullable Property property(@Nullable MemberElement element) {
        return element == null ? null : new Property(type, element);
    }

    private Map<String, MethodElement> components() {
        if (components == null) {
            components = recordComponents();
        }
        return components;
    }

    /**
     * The readable properties of a class by the names of their fields, as the default property
     * fetcher reads them: a property that {@code @GraphQLName} names for a field, even by its own
     * name, takes precedence over one whose Java name is the field's, in whichever order the class
     * declares them. Of two properties that {@code @GraphQLName} names for the same field, the
     * second is put in {@code ambiguous}: a field of the schema that reads it fails the compilation,
     * as which of them the fetcher reads would depend on their order.
     */
    private static Map<String, PropertyElement> properties(ClassElement type, Map<String, PropertyElement> ambiguous) {
        Map<String, PropertyElement> named = new HashMap<>();
        Map<String, PropertyElement> plain = new HashMap<>();
        for (PropertyElement property : JavaTypes.beanProperties(type)) {
            if (!isReadable(property)) {
                continue;
            }
            String name = JavaTypes.graphQLName(property, property.getName());
            if (!isNamed(property)) {
                plain.putIfAbsent(name, property);
            } else if (named.putIfAbsent(name, property) != null) {
                ambiguous.putIfAbsent(name, property);
            }
        }
        plain.forEach(named::putIfAbsent);
        return named;
    }

    /**
     * The accessors of the components of a record that its bean properties lack, by their GraphQL
     * names. A component is named and ignored as its property would be, and, as of properties, one
     * that {@code @GraphQLName} names for a field takes precedence over one whose Java name is the
     * field's, in whichever order the record declares them; of two that {@code @GraphQLName} names
     * for the same field, the second is ambiguous.
     */
    private Map<String, MethodElement> recordComponents() {
        Map<String, MethodElement> named = new HashMap<>();
        Map<String, MethodElement> plain = new HashMap<>();
        for (FieldElement component : componentsWithoutProperty()) {
            MethodElement accessor = accessor(component).orElse(null);
            if (accessor == null) {
                continue;
            }
            String name = componentName(component, accessor);
            if (!isNamed(accessor) && !isNamed(component)) {
                plain.putIfAbsent(name, accessor);
            } else if (named.putIfAbsent(name, accessor) != null) {
                ambiguousComponents.putIfAbsent(name, accessor);
            }
        }
        plain.forEach(named::putIfAbsent);
        return named;
    }

    /**
     * The components of a record that its bean properties lack: under Groovy, a precompiled
     * generic record, such as {@code Connection<T>}, has no bean properties, though the
     * introspection that reads it at runtime has them. The components are the record's instance
     * fields, which a record has for its components only, rather than the parameters of its primary
     * constructor, which may be a {@code @Creator} factory. A component that has a bean property is
     * left to the property, so that a component renamed or ignored there is not found by its Java
     * name.
     */
    private List<FieldElement> componentsWithoutProperty() {
        if (!type.isRecord()) {
            return List.of();
        }
        Set<String> resolved = new HashSet<>();
        JavaTypes.beanProperties(type).forEach(property -> resolved.add(property.getName()));
        return type.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyInstance().onlyDeclared()).stream()
                .filter(component -> !resolved.contains(component.getName()))
                .toList();
    }

    /**
     * @return the accessor of a component of a record, unless the component is ignored for output,
     * with its own annotations: the name of the record, for one, is not that of each component
     */
    private Optional<MethodElement> accessor(FieldElement component) {
        return type.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance().onlyAccessible().named(component.getName()))
                .stream()
                .filter(method -> method.getParameters().length == 0)
                .findFirst()
                .map(JavaTypes::withoutClassAnnotations)
                .filter(method -> !JavaTypes.isIgnoredOutput(method) && !JavaTypes.isIgnoredOutput(component));
    }

    /**
     * @return the properties, and then the components, that have an access annotation, by the
     * field each is named for: every component, unlike {@link #recordComponents}, which finds the
     * one that the fetcher reads
     */
    private Map<String, List<Property>> restrictedProperties() {
        Map<String, List<Property>> found = new HashMap<>();
        for (PropertyElement element : JavaTypes.beanProperties(type)) {
            Property property = new Property(type, element);
            if (isReadable(element) && (property.hasAccessAnnotation() || AccessAnnotations.isMissingOnAccessor(property, context))) {
                found.computeIfAbsent(JavaTypes.graphQLName(element, element.getName()), name -> new ArrayList<>()).add(property);
            }
        }
        for (FieldElement component : componentsWithoutProperty()) {
            accessor(component).ifPresent(accessor -> {
                Property property = new Property(type, accessor);
                if (property.hasAccessAnnotation()) {
                    found.computeIfAbsent(componentName(component, accessor), name -> new ArrayList<>()).add(property);
                }
            });
        }
        return found;
    }

    private static String componentName(FieldElement component, MethodElement accessor) {
        return JavaTypes.graphQLName(accessor, JavaTypes.graphQLName(component, component.getName()));
    }

    private static boolean isReadable(PropertyElement property) {
        return !JavaTypes.isIgnoredOutput(property) && !property.isWriteOnly();
    }

    /**
     * @return whether {@code @GraphQLName} names the element
     */
    private static boolean isNamed(Element element) {
        return element.stringValue(GraphQLName.class).filter(value -> !value.isEmpty()).isPresent();
    }

    /**
     * A bean property of a class, or a component of a record that has no bean property for it.
     *
     * @param owner   the class
     * @param element the property, or the accessor of the component
     */
    record Property(ClassElement owner, MemberElement element) {

        /**
         * @return its name in Java
         */
        String name() {
            return element.getName();
        }

        /**
         * @return whether it is a component of a record
         */
        boolean isComponent() {
            return element instanceof MethodElement;
        }

        /**
         * @return what messages call it: a property or a component
         */
        String kind() {
            return isComponent() ? "component" : "property";
        }

        /**
         * @return the type of its value
         */
        ClassElement type() {
            return element instanceof MethodElement accessor
                    ? accessor.getGenericReturnType()
                    : ((PropertyElement) element).getGenericType();
        }

        /**
         * @return whether it has an access annotation: that of a record applies to its components
         * too, and one that targets fields only is on the field of a component, rather than on its
         * accessor
         */
        boolean hasAccessAnnotation() {
            return JavaTypes.hasAccessAnnotation(element)
                    || isComponent() && (JavaTypes.hasAccessAnnotation(owner) || members().anyMatch(JavaTypes::hasAccessAnnotation));
        }

        /**
         * @return the elements that can have an annotation of it: the property, its getter, setter and
         * field, or the accessor and the field of the component
         */
        Stream<MemberElement> members() {
            if (element instanceof PropertyElement property) {
                return Stream.concat(Stream.of(property),
                        Stream.<Optional<? extends MemberElement>>of(property.getReadMethod(), property.getWriteMethod(), property.getField())
                                .flatMap(Optional::stream));
            }
            return Stream.concat(Stream.of(element),
                    owner.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyInstance().onlyDeclared().named(name())).stream());
        }
    }
}
