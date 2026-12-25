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
import graphql.schema.GraphQLCompositeType;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLOutputType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLTypeUtil;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.graphql.processor.ClientSelectionChecker.Place;
import io.micronaut.graphql.processor.ClientSelectionChecker.Selection;
import io.micronaut.graphql.processor.ClientSelectionChecker.Selections;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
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
    private final Set<Place> places = new LinkedHashSet<>();
    private final Set<Read> read = new HashSet<>();

    ClientTypenames(ClientSelectionChecker checker, ClientOperationChecker parent, GraphQLSchema schema) {
        this.checker = checker;
        this.parent = parent;
        this.schema = schema;
    }

    /**
     * @return the selection sets that {@code __typename} is added to
     */
    Set<Place> places() {
        return places;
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
                    // both mappers take the @JsonTypeInfo of a map for its values
                    ClientSelectionChecker.possibleTypes(schema, composite).forEach(object -> checker.collectOf(object, selections).values()
                        .forEach(field -> add(field.type(), field.selections(), fieldType, property)));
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
        Element typeInfo = sources.stream().filter(source -> source.hasStereotype(TYPE_INFO)).findFirst().orElse(null);
        // Micronaut Serialization reads a concrete class as any other class if it only inherits @JsonTypeInfo, or is
        // final. Jackson Databind, which may read it if it is on the class path, reads it by the type name
        boolean plain = parent.isSerde() && !javaType.isInterface() && !javaType.isAbstract() && !KspSources.isKotlinSealed(javaType)
            && (javaType.isFinal() || (property == null || !property.hasStereotype(TYPE_INFO))
                && Stream.concat(parent.mixins(javaType), Stream.of(javaType)).noneMatch(source -> source.hasDeclaredStereotype(TYPE_INFO)));
        String include = typeInfo == null ? "" : typeInfo.stringValue(TYPE_INFO, "include").orElse("");
        boolean byTypename = !plain && typeInfo != null && typeInfo.stringValue(TYPE_INFO, "property").filter(TYPENAME::equals).isPresent()
            // the name is the key of the wrapping object
            && !include.equals("WRAPPER_OBJECT")
            // the name is beside the property, where __typename is that of the object that has the property
            && !(include.equals("EXTERNAL_PROPERTY") && typeInfo == property);
        // the subtypes of a type may hold the type again
        if (!read.add(new Read(JavaTypes.describe(javaType), byTypename, type.getName(), selections))) {
            return;
        }
        List<GraphQLObjectType> objects = ClientSelectionChecker.possibleTypes(schema, type);
        // nothing to add where a value of every possible type has the key without a condition
        if (byTypename && !checker.isSubscriptionRoot(selections) && !objects.stream()
            .map(object -> checker.collectOf(object, selections).get(TYPENAME))
            .allMatch(key -> key != null && !key.conditional())) {
            selections.occurrences().stream().filter(occurrence -> !selectsTypename(occurrence.selectionSet()))
                .forEach(occurrence -> places.add(occurrence.place()));
        }
        Map<String, Subtype> subtypes = new LinkedHashMap<>();
        collectSubtypes(sources, subtypes);
        if ((javaType.isInterface() || javaType.isAbstract()) && !javaType.isSealed()) {
            // kapt does not show that a type of Kotlin is sealed, nor which classes it permits
            parent.packageClasses(javaType).forEach(found -> addSubtype(found, List.of(), subtypes));
        }
        subtypes.values().removeIf(subtype -> !subtype.type().isAssignable(javaType.getName()));
        subtypes.computeIfAbsent(javaType.getName(), name -> new Subtype(javaType, new HashSet<>()));
        boolean byName = byTypename && typeInfo.stringValue(TYPE_INFO, "use").filter("NAME"::equals).isPresent();
        Set<String> typeNames = objects.stream().map(GraphQLObjectType::getName).collect(Collectors.toSet());
        Map<Subtype, Map<String, Element>> properties = new LinkedHashMap<>();
        subtypes.values().forEach(subtype -> properties.put(subtype,
            readProperties(subtype.type() == javaType ? javaType : withTypeArguments(subtype.type(), javaType))));
        for (GraphQLObjectType object : objects) {
            Map<String, Selection> fields = checker.collectOf(object, selections);
            boolean named = byName && subtypes.values().stream().anyMatch(subtype -> subtype.isNamed(object.getName()));
            properties.forEach((subtype, read) -> {
                // the classes that are named for the type read it, or else those that are named for no other
                if (!byName || (named ? subtype.isNamed(object.getName()) : subtype.isDefault() || typeNames.stream().noneMatch(subtype::isNamed))) {
                    read.forEach((name, holder) -> {
                        Selection field = fields.get(name);
                        if (field != null) {
                            add(field.type(), field.selections(), ClientSelectionChecker.propertyType(holder), holder);
                        }
                    });
                }
            });
        }
    }

    /**
     * @return the properties by the JSON names that each mapper that may read the class gives them, without those
     * whose name is not known: they hold the value of a field that is not known either
     */
    private Map<String, Element> readProperties(ClassElement type) {
        Map<String, Element> properties = new LinkedHashMap<>();
        for (JsonNames names : JsonNames.possible(type, parent.isDatabind())) {
            properties.putAll(ClientSelectionChecker.readProperties(type, names, new HashSet<>()));
        }
        return properties;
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
     * Adds the subtypes that annotations name or a sealed type permits, and those of each.
     */
    private void collectSubtypes(List<? extends Element> sources, Map<String, Subtype> subtypes) {
        for (Element source : sources) {
            for (Map.Entry<String, String> member : DEFAULTS) {
                source.stringValue(member.getKey(), member.getValue()).flatMap(parent::classElement)
                    .ifPresent(type -> addSubtype(type, List.of(Subtype.DEFAULT), subtypes));
            }
            for (AnnotationValue<Annotation> entry : source.findAnnotation(SUB_TYPES).map(a -> a.getAnnotations("value")).orElse(List.of())) {
                List<String> names = Stream.concat(entry.stringValue("name").stream(), Stream.of(entry.stringValues("names"))).toList();
                entry.stringValue().flatMap(parent::classElement).ifPresent(type -> addSubtype(type, names, subtypes));
            }
            if (source instanceof ClassElement type && type.isSealed()) {
                type.getPermittedSubclasses().forEach(subtype -> addSubtype(subtype, List.of(), subtypes));
            }
        }
    }

    private void addSubtype(ClassElement type, List<String> names, Map<String, Subtype> subtypes) {
        Subtype subtype = subtypes.get(type.getName());
        if (subtype == null) {
            subtype = new Subtype(type, new HashSet<>());
            subtypes.put(type.getName(), subtype);
            Stream.concat(parent.mixins(type), Stream.of(type)).flatMap(source -> source.stringValue(TYPE_NAME).stream()).forEach(subtype.names()::add);
            collectSubtypes(List.of(type), subtypes);
        }
        names.stream().filter(name -> !name.isEmpty()).forEach(subtype.names()::add);
    }

    /**
     * A class that values are read into.
     *
     * @param type  the class
     * @param names the type names that annotations give it, and {@link #DEFAULT} if it takes values of any other name
     */
    private record Subtype(ClassElement type, Set<String> names) {

        private static final String DEFAULT = "*";

        boolean isDefault() {
            return names.contains(DEFAULT);
        }

        boolean isNamed(String name) {
            return names.contains(name)
                || names.stream().allMatch(DEFAULT::equals) && type.getName().equals(type.getPackageName() + "." + name);
        }
    }

    private record Read(String javaType, boolean byTypename, String type, Selections selections) {
    }
}
