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

import graphql.introspection.Introspection;
import graphql.language.Field;
import graphql.language.SelectionSet;
import graphql.language.SourceLocation;
import graphql.schema.GraphQLCompositeType;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLOutputType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLTypeUtil;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.graphql.processor.ClientSelectionChecker.Selection;
import io.micronaut.graphql.processor.ClientSelectionChecker.Selections;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Finds where a client reads the value of an operation into a type whose {@code @JsonTypeInfo}
 * names the property {@code __typename}, and the operation does not always select it.
 *
 * @since 6.0.0
 */
final class ClientTypenames {

    private static final String TYPENAME = Introspection.TypeNameMetaFieldDef.getName();
    private static final String TYPE_INFO = "com.fasterxml.jackson.annotation.JsonTypeInfo";
    private static final String SUB_TYPES = "com.fasterxml.jackson.annotation.JsonSubTypes";
    private static final String TYPE_NAME = "com.fasterxml.jackson.annotation.JsonTypeName";
    /**
     * The members that name the class of a value whose {@code __typename} is not that of a subtype.
     */
    private static final List<Map.Entry<String, String>> DEFAULTS = List.of(
        Map.entry(TYPE_INFO, "defaultImpl"),
        Map.entry("io.micronaut.context.annotation.DefaultImplementation", "value"),
        Map.entry("io.micronaut.serde.annotation.Serdeable$Deserializable", "as"),
        Map.entry("tools.jackson.databind.annotation.JsonDeserialize", "as"));

    private final ClientSelectionChecker checker;
    private final ClientOperationChecker parent;
    private final GraphQLSchema schema;
    private final Set<SourceLocation> selectionSets = new LinkedHashSet<>();
    private final Set<Read> read = new HashSet<>();
    private final Set<String> misnamed = new HashSet<>();

    ClientTypenames(ClientSelectionChecker checker, ClientOperationChecker parent, GraphQLSchema schema) {
        this.checker = checker;
        this.parent = parent;
        this.schema = schema;
    }

    /**
     * @return where each selection set begins that {@code __typename} is added to
     */
    Set<SourceLocation> selectionSets() {
        return selectionSets;
    }

    /**
     * @param type       the type of a field in the schema
     * @param selections what the operation selects of it
     * @param javaType   the type its value is read into
     * @param property   the property that holds the value, or null if none does
     */
    void add(GraphQLOutputType type, Selections selections, ClassElement javaType, @Nullable Element property) {
        // kapt gives a List<Item> of Kotlin as a List<? extends Item>
        ClassElement valueType = JavaTypes.upperBound(JavaTypes.isNamed(javaType, JavaTypes.OPTIONAL) ? JavaTypes.elementType(javaType) : javaType);
        if (valueType == null) {
            return;
        }
        switch (GraphQLTypeUtil.unwrapNonNull(type)) {
            case GraphQLList list when JavaTypes.isCollection(valueType) ->
                add((GraphQLOutputType) list.getWrappedType(), selections, JavaTypes.elementType(valueType), property);
            case GraphQLCompositeType composite when JavaTypes.isMap(valueType) -> {
                ClassElement fieldType = valueType.getTypeArguments("java.util.Map").get("V");
                if (fieldType != null) {
                    checker.collect(composite, selections).values().forEach(field -> add(field.type(), field.selections(), fieldType, null));
                }
            }
            case GraphQLCompositeType composite when ClientOperationChecker.isBean(valueType) ->
                addObject(composite, selections, valueType, property);
            default -> {
                // a value without fields
            }
        }
    }

    private void addObject(GraphQLCompositeType type, Selections selections, ClassElement javaType, @Nullable Element property) {
        // what says how the value is read, the nearest first
        List<Element> sources = Stream.concat(Stream.ofNullable(property),
            JavaTypes.hierarchy(javaType).stream().flatMap(source -> Stream.concat(parent.mixins(source), Stream.of(source)))).toList();
        Element typeInfo = sources.stream().filter(source -> source.hasAnnotation(TYPE_INFO)).findFirst().orElse(null);
        boolean byTypename = typeInfo != null && typeInfo.stringValue(TYPE_INFO, "property").filter(TYPENAME::equals).isPresent();
        // the subtypes of a type may hold the type again
        if (!read.add(new Read(JavaTypes.describe(javaType), byTypename, type.getName(), selections))) {
            return;
        }
        Map<String, Selection> fields = checker.collect(type, selections);
        if (byTypename && !isSubscription(type)) {
            Selection typename = fields.get(TYPENAME);
            if (typename == null || typename.conditional() || !typename.name().equals(TYPENAME)) {
                selections.occurrences().stream().map(ClientSelectionChecker.Occurrence::selectionSet)
                    .filter(selectionSet -> !selectsTypename(selectionSet))
                    .forEach(selectionSet -> selectionSets.add(selectionSet.getSourceLocation()));
            }
        }
        Map<String, Subtype> subtypes = new LinkedHashMap<>();
        collectSubtypes(sources, subtypes);
        if ((javaType.isInterface() || javaType.isAbstract()) && !javaType.isSealed()) {
            // kapt does not show that a type of Kotlin is sealed, nor which classes it permits
            parent.packageClasses(javaType).forEach(found -> subtypes.putIfAbsent(found.getName(), new Subtype(found, List.of())));
        }
        subtypes.values().removeIf(subtype -> !subtype.type().isAssignable(javaType.getName()));
        if (byTypename && typeInfo.stringValue(TYPE_INFO, "use").filter("NAME"::equals).isPresent()) {
            checkNames(javaType, subtypes);
        }
        Stream.concat(Stream.of(javaType), subtypes.values().stream().map(subtype -> withTypeArguments(subtype.type(), javaType))).forEach(valueType ->
            ClientSelectionChecker.readProperties(valueType).forEach((name, read) -> {
                Selection field = fields.get(name);
                if (field != null) {
                    add(field.type(), field.selections(), ClientSelectionChecker.propertyType(read), read);
                }
            }));
    }

    /**
     * @return the subtype with the type arguments of its supertype, as {@code Ok<Item>} for {@code Result<Item>}
     */
    private static ClassElement withTypeArguments(ClassElement subtype, ClassElement supertype) {
        Map<String, ClassElement> typeArguments = new LinkedHashMap<>(subtype.getTypeArguments());
        subtype.getTypeArguments(supertype.getName()).forEach((name, argument) -> {
            ClassElement given = supertype.getTypeArguments().get(name);
            if (given != null && argument instanceof GenericPlaceholderElement variable) {
                typeArguments.replace(variable.getVariableName(), given);
            }
        });
        return typeArguments.isEmpty() ? subtype : subtype.withTypeArguments(typeArguments);
    }

    /**
     * @return whether a selection set selects {@code __typename} itself, without a condition
     */
    private static boolean selectsTypename(SelectionSet selectionSet) {
        return selectionSet.getSelections().stream().anyMatch(selection -> selection instanceof Field field
            && field.getName().equals(TYPENAME) && field.getAlias() == null && field.getDirectives().isEmpty());
    }

    /**
     * GraphQL does not allow {@code __typename} on the root of a subscription.
     */
    private boolean isSubscription(GraphQLCompositeType type) {
        GraphQLObjectType subscription = schema.getSubscriptionType();
        return subscription != null && subscription.getName().equals(type.getName());
    }

    /**
     * Adds the subtypes that annotations name or a sealed type permits, and those of each.
     */
    private void collectSubtypes(List<? extends Element> sources, Map<String, Subtype> subtypes) {
        boolean listed = false;
        for (Element source : sources) {
            for (Map.Entry<String, String> member : DEFAULTS) {
                source.stringValue(member.getKey(), member.getValue()).ifPresent(name -> addSubtype(name, List.of(), subtypes));
            }
            for (AnnotationValue<Annotation> entry : source.findAnnotation(SUB_TYPES).map(a -> a.getAnnotations("value")).orElse(List.of())) {
                listed = true;
                List<String> names = Stream.concat(entry.stringValue("name").stream(), Stream.of(entry.stringValues("names")))
                    .filter(name -> !name.isEmpty()).toList();
                entry.stringValue().ifPresent(name -> addSubtype(name, names.isEmpty() ? null : names, subtypes));
            }
        }
        for (Element source : sources) {
            if (source instanceof ClassElement type && type.isSealed()) {
                for (ClassElement subtype : type.getPermittedSubclasses()) {
                    // Jackson Databind does not know a permitted class that a list leaves out
                    addSubtype(subtype, listed ? List.of() : null, subtypes);
                }
            }
        }
    }

    private void addSubtype(String className, @Nullable List<String> names, Map<String, Subtype> subtypes) {
        parent.classElement(className).ifPresent(type -> addSubtype(type, names, subtypes));
    }

    /**
     * @param names the names of the subtype, or null for its own
     */
    private void addSubtype(ClassElement type, @Nullable List<String> names, Map<String, Subtype> subtypes) {
        if (!subtypes.containsKey(type.getName())) {
            // a nested class is named with its outer class, as in Outer$Book
            String className = type.getName().substring(type.getName().lastIndexOf('.') + 1);
            boolean abstractType = type.isInterface() || type.isAbstract() || type.isSealed();
            subtypes.put(type.getName(), new Subtype(type, names != null ? names : abstractType ? List.of()
                : List.of(type.stringValue(TYPE_NAME).filter(name -> !name.isEmpty()).orElse(className))));
            collectSubtypes(List.of(type), subtypes);
        }
    }

    private void checkNames(ClassElement javaType, Map<String, Subtype> subtypes) {
        List<String> unknown = new ArrayList<>();
        subtypes.values().forEach(subtype -> subtype.names().stream().filter(name -> !(schema.getType(name) instanceof GraphQLObjectType))
            .forEach(name -> unknown.add(name + " (" + subtype.type().getName() + ")")));
        if (!unknown.isEmpty() && misnamed.add(javaType.getName())) {
            parent.warn("The result of " + parent.describe() + " is read into a subtype of " + javaType.getName() + " by __typename, but the"
                + " schema has no object type " + String.join(", ", unknown) + ". Give the subtype the name of its object type with"
                + " @JsonSubTypes or @JsonTypeName");
        }
    }

    private record Read(String javaType, boolean byTypename, String type, Selections selections) {
    }

    private record Subtype(ClassElement type, List<String> names) {
    }
}
