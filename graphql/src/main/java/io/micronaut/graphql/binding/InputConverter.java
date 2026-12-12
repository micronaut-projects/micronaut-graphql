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
package io.micronaut.graphql.binding;

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.beans.BeanIntrospector;
import io.micronaut.core.beans.BeanProperty;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.annotation.GraphQLIgnore;
import io.micronaut.graphql.annotation.GraphQLName;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Array;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Converts the coerced value of an argument, as GraphQL Java gives it, to the type of the
 * parameter it binds to. Input objects arrive as maps and are built through bean introspection,
 * so no reflection is used.
 *
 * @since 6.0.0
 */
final class InputConverter {

    private final ConversionService conversionService;
    /**
     * The constructor parameter or property that the annotation processor bound each input
     * field to, by field, by the name of the class it builds.
     */
    private final Map<String, Map<String, String>> boundProperties;
    /**
     * The input field that sets each constructor parameter or property of a class, by its Java
     * name: those the annotation processor bound, empty for a class it bound none of.
     */
    private final ClassValue<Map<String, String>> boundFields = new ClassValue<>() {
        @Override
        protected Map<String, String> computeValue(Class<?> type) {
            Map<String, String> fields = new HashMap<>();
            Set<String> ambiguous = new HashSet<>();
            boundProperties.getOrDefault(type.getName(), Map.of()).forEach((field, property) -> {
                if (fields.putIfAbsent(property, field) != null) {
                    ambiguous.add(property);
                }
            });
            fields.keySet().removeAll(ambiguous);
            return Map.copyOf(fields);
        }
    };

    /**
     * @param conversionService the conversion service
     */
    InputConverter(ConversionService conversionService) {
        this(conversionService, Map.of());
    }

    /**
     * @param conversionService the conversion service
     * @param boundProperties   the constructor parameter or property that each input field
     *                          sets, by field, by the name of the class it builds
     */
    InputConverter(ConversionService conversionService, Map<String, Map<String, String>> boundProperties) {
        this.conversionService = conversionService;
        this.boundProperties = boundProperties;
    }

    /**
     * Reads the lines of the indexes of the annotation processor: an input field that modules
     * compiled separately bound to properties of different names is left to the introspection.
     *
     * @param lines the {@code class#field=property} lines
     * @return the property that each input field sets, by field, by the name of the class it builds
     */
    static Map<String, Map<String, String>> boundProperties(Iterable<String> lines) {
        Map<String, Map<String, String>> properties = new HashMap<>();
        Set<String> ambiguous = new HashSet<>();
        for (String line : lines) {
            int hash = line.indexOf('#');
            int equals = line.indexOf('=', hash + 1);
            if (hash <= 0 || equals <= hash + 1 || equals == line.length() - 1) {
                continue;
            }
            String className = line.substring(0, hash);
            String field = line.substring(hash + 1, equals);
            String property = line.substring(equals + 1);
            String previous = properties.computeIfAbsent(className, name -> new HashMap<>()).putIfAbsent(field, property);
            if (previous != null && !previous.equals(property)) {
                ambiguous.add(className + "#" + field);
            }
        }
        Map<String, Map<String, String>> unambiguous = new HashMap<>();
        properties.forEach((className, fields) -> {
            Map<String, String> kept = new HashMap<>(fields);
            kept.keySet().removeIf(field -> ambiguous.contains(className + "#" + field));
            if (!kept.isEmpty()) {
                unambiguous.put(className, Map.copyOf(kept));
            }
        });
        return Map.copyOf(unambiguous);
    }

    /**
     * Converts a value that may have been omitted.
     *
     * @param present whether the value was sent
     * @param value   the value
     * @param target  the type to convert to
     * @return the converted value
     */
    @Nullable Object convert(boolean present, @Nullable Object value, Argument<?> target) {
        if (target.getType() == InputValue.class) {
            return present ? InputValue.of(convert(value, typeArgument(target))) : InputValue.omitted();
        }
        return convert(value, target);
    }

    /**
     * Converts a value.
     *
     * @param value  the value
     * @param target the type to convert to
     * @return the converted value
     */
    @Nullable Object convert(@Nullable Object value, Argument<?> target) {
        Class<?> type = target.getType();
        if (type == Optional.class) {
            return Optional.ofNullable(convert(value, typeArgument(target)));
        }
        if (value == null) {
            return null;
        }
        if (type == Object.class) {
            return value;
        }
        if (value instanceof Map<?, ?> map && !Map.class.isAssignableFrom(type)) {
            return instantiate(map, target.getType());
        }
        if (value instanceof Collection<?> collection && isCollection(type)) {
            return convertCollection(collection, target);
        }
        Class<?> wrapper = target.getWrapperType();
        if (wrapper.isInstance(value)) {
            return value;
        }
        if (value instanceof OffsetDateTime dateTime) {
            // the DateTime scalar of a code-first schema gives an OffsetDateTime
            if (type == Instant.class) {
                return dateTime.toInstant();
            }
            if (type == ZonedDateTime.class) {
                return dateTime.toZonedDateTime();
            }
        }
        return conversionService.convertRequired(value, target);
    }

    private static boolean isCollection(Class<?> type) {
        return type.isArray() || Iterable.class.isAssignableFrom(type);
    }

    private Object convertCollection(Collection<?> values, Argument<?> target) {
        Class<?> type = target.getType();
        if (type.isArray()) {
            Argument<?> component = Argument.of(type.getComponentType());
            Object array = Array.newInstance(type.getComponentType(), values.size());
            int i = 0;
            for (Object value : values) {
                Array.set(array, i++, convert(value, component));
            }
            return array;
        }
        Argument<?> element = typeArgument(target);
        Collection<Object> converted = Set.class.isAssignableFrom(type)
                ? (type.isAssignableFrom(LinkedHashSet.class) ? new LinkedHashSet<>(values.size()) : new HashSet<>(values.size()))
                : new ArrayList<>(values.size());
        for (Object value : values) {
            converted.add(convert(value, element));
        }
        if (type.isInstance(converted)) {
            return converted;
        }
        return conversionService.convertRequired(converted, target);
    }

    private <T> T instantiate(Map<?, ?> values, Class<T> type) {
        BeanIntrospection<T> introspection = BeanIntrospector.SHARED.findIntrospection(type)
                .orElseThrow(() -> new IllegalStateException("The input type " + type.getName()
                        + " has no bean introspection. Annotate it with @Introspected or @Serdeable"));
        Map<String, String> bound = boundFields.get(type);
        Argument<?>[] constructorArguments = introspection.getConstructorArguments();
        Object[] arguments = new Object[constructorArguments.length];
        Set<String> constructed = new HashSet<>(constructorArguments.length);
        for (int i = 0; i < constructorArguments.length; i++) {
            Argument<?> argument = constructorArguments[i];
            String name = fieldName(bound, argument.getAnnotationMetadata(), argument.getName());
            constructed.add(argument.getName());
            if (name == null || introspection.getProperty(argument.getName()).map(property -> isIgnored(property.getAnnotationMetadata())).orElse(false)) {
                // not an input field: a record component the schema ignores
                arguments[i] = argument.getType() == InputValue.class ? InputValue.omitted() : null;
                continue;
            }
            arguments[i] = convert(values.containsKey(name), values.get(name), argument);
        }
        T bean = introspection.instantiate(false, arguments);
        for (BeanProperty<T, Object> property : introspection.getBeanProperties()) {
            if (property.isReadOnly() || constructed.contains(property.getName()) || isIgnored(property.getAnnotationMetadata())) {
                continue;
            }
            String name = fieldName(bound, property.getAnnotationMetadata(), property.getName());
            if (name == null) {
                continue;
            }
            if (values.containsKey(name)) {
                property.set(bean, convert(true, values.get(name), property.asArgument()));
            } else if (InputValue.class.equals(property.getType())) {
                // an omitted field is told apart from an explicit null, as for a constructor parameter
                property.set(bean, InputValue.omitted());
            }
        }
        return bean;
    }

    /**
     * The input field that sets a constructor parameter or property: the one the annotation
     * processor bound it to, else the one its introspection names, unless the processor bound
     * that field to another.
     *
     * @param bound              the input field of each constructor parameter or property the processor bound, by its Java name
     * @param annotationMetadata the annotation metadata of the constructor parameter or property
     * @param name               its Java name
     * @return the name of its input field, or {@code null} if no field sets it
     */
    private static @Nullable String fieldName(Map<String, String> bound, AnnotationMetadata annotationMetadata, String name) {
        String field = bound.get(name);
        if (field != null) {
            return field;
        }
        field = graphQLName(annotationMetadata, name);
        return bound.containsValue(field) ? null : field;
    }

    /**
     * @param annotationMetadata the annotation metadata of a property or parameter
     * @param name               its Java name
     * @return its GraphQL name
     */
    static String graphQLName(AnnotationMetadata annotationMetadata, String name) {
        return annotationMetadata.stringValue(GraphQLName.class).filter(s -> !s.isEmpty()).orElse(name);
    }

    /**
     * @return whether {@code @GraphQLIgnore} leaves the property out of the input type
     */
    private static boolean isIgnored(AnnotationMetadata annotationMetadata) {
        return annotationMetadata.hasAnnotation(GraphQLIgnore.class)
                && annotationMetadata.booleanValue(GraphQLIgnore.class, "input").orElse(true);
    }

    private static Argument<?> typeArgument(Argument<?> argument) {
        return argument.getFirstTypeVariable().orElse(Argument.OBJECT_ARGUMENT);
    }
}
