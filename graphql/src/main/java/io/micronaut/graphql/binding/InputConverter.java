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

    InputConverter(ConversionService conversionService) {
        this.conversionService = conversionService;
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
        Argument<?>[] constructorArguments = introspection.getConstructorArguments();
        Object[] arguments = new Object[constructorArguments.length];
        Set<String> constructed = new HashSet<>(constructorArguments.length);
        for (int i = 0; i < constructorArguments.length; i++) {
            Argument<?> argument = constructorArguments[i];
            String name = inputName(argument.getAnnotationMetadata(), argument.getName());
            constructed.add(argument.getName());
            if (introspection.getProperty(argument.getName()).map(property -> isIgnored(property.getAnnotationMetadata())).orElse(false)) {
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
            String name = inputName(property.getAnnotationMetadata(), property.getName());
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
     * @param annotationMetadata the annotation metadata of a property or parameter
     * @param name               its Java name
     * @return its GraphQL name
     */
    static String graphQLName(AnnotationMetadata annotationMetadata, String name) {
        return annotationMetadata.stringValue(GraphQLName.class).filter(s -> !s.isEmpty()).orElse(name);
    }

    /**
     * @param annotationMetadata the annotation metadata of a property or constructor parameter of an input class
     * @param name               its Java name
     * @return its name as a field of the input type: {@code @GraphQLName(input = ...)}, or else its GraphQL name
     */
    static String inputName(AnnotationMetadata annotationMetadata, String name) {
        return annotationMetadata.stringValue(GraphQLName.class, "input").filter(s -> !s.isEmpty())
                .orElseGet(() -> graphQLName(annotationMetadata, name));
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
