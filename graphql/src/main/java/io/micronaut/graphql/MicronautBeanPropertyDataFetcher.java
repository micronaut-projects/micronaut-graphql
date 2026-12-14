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
package io.micronaut.graphql;

import graphql.schema.DataFetcherFactory;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.LightDataFetcher;
import graphql.schema.PropertyDataFetcher;
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.beans.BeanIntrospector;
import io.micronaut.core.beans.BeanProperty;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.graphql.annotation.GraphQLIgnore;
import io.micronaut.graphql.annotation.GraphQLName;
import io.micronaut.graphql.binding.FormattedValues;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * A GraphQL data fetcher that prefers Micronaut bean introspection before
 * falling back to GraphQL Java's reflective property lookup for non-introspected types.
 *
 * @param <T> The fetched type
 * @since 1.0
 */
final class MicronautBeanPropertyDataFetcher<T> implements LightDataFetcher<T> {

    private static final MicronautBeanPropertyDataFetcher<Object> INSTANCE = new MicronautBeanPropertyDataFetcher<>();
    private static final DataFetcherFactory<Object> FACTORY = environment -> INSTANCE;
    private static final Object UNRESOLVED = new Object();
    private static final Object HIDDEN = new Object();
    // per source class, what each field name reads: the fields of a schema bound the maps
    private static final ClassValue<Map<String, Object>> RESOLUTIONS = new ClassValue<>() {
        @Override
        protected Map<String, Object> computeValue(Class<?> type) {
            return new ConcurrentHashMap<>();
        }
    };

    private MicronautBeanPropertyDataFetcher() {
    }

    static DataFetcherFactory<Object> factory() {
        return FACTORY;
    }

    @Override
    @SuppressWarnings("unchecked")
    public @Nullable T get(GraphQLFieldDefinition fieldDefinition, @Nullable Object source, Supplier<DataFetchingEnvironment> environmentSupplier) throws Exception {
        if (source == null) {
            return null;
        }
        String propertyName = fieldDefinition.getName();
        if (source instanceof Map<?, ?> map) {
            return (T) unwrap(map.get(propertyName));
        }
        Object propertyValue = readIntrospectedProperty(propertyName, source);
        if (propertyValue != UNRESOLVED) {
            return (T) unwrap(propertyValue);
        }
        return (T) unwrap(PropertyDataFetcher.fetching(propertyName).get(fieldDefinition, source, environmentSupplier));
    }

    @Override
    public @Nullable T get(DataFetchingEnvironment environment) throws Exception {
        return get(environment.getFieldDefinition(), environment.getSource(), () -> environment);
    }

    @SuppressWarnings("unchecked")
    private static @Nullable Object readIntrospectedProperty(String propertyName, Object source) {
        Object resolution = RESOLUTIONS.get(source.getClass()).computeIfAbsent(propertyName,
                name -> resolve(source.getClass(), name));
        if (resolution == UNRESOLVED) {
            return UNRESOLVED;
        }
        if (resolution == HIDDEN) {
            return null;
        }
        if (resolution instanceof FormattedProperty formatted) {
            // a date, a time or a number in the format of its @Format
            return FormattedValues.format(formatted.property().get(source), formatted.property().getAnnotationMetadata(),
                    ConversionService.SHARED);
        }
        return ((BeanProperty<Object, Object>) resolution).get(source);
    }

    /**
     * @return the property that the field reads, as a {@link FormattedProperty} if its value is
     * formatted, {@link #HIDDEN} when the field reads nothing,
     * or {@link #UNRESOLVED} when the type is not introspected or has no such property
     */
    @SuppressWarnings("unchecked")
    private static Object resolve(Class<?> type, String propertyName) {
        Object resolution = resolveProperty(type, propertyName);
        if (resolution instanceof BeanProperty<?, ?> property && FormattedValues.isFormatted(property.getAnnotationMetadata())) {
            return new FormattedProperty((BeanProperty<Object, Object>) property);
        }
        return resolution;
    }

    private static Object resolveProperty(Class<?> type, String propertyName) {
        BeanIntrospection<?> introspection = BeanIntrospector.SHARED.findIntrospection(type).orElse(null);
        if (introspection == null) {
            return UNRESOLVED;
        }
        // a property renamed to the field comes first: the property of the field's Java name may
        // itself be renamed to another field. An ignored or write-only property renamed to the
        // field does not hide a readable one, but leaves the field to no reflective fallback
        boolean hidden = false;
        for (BeanProperty<?, Object> property : introspection.getBeanProperties()) {
            if (propertyName.equals(property.stringValue(GraphQLName.class).filter(s -> !s.isEmpty()).orElse(null))) {
                if (isHidden(property)) {
                    hidden = true;
                } else {
                    return property;
                }
            }
        }
        BeanProperty<?, Object> direct = introspection.getProperty(propertyName).orElse(null);
        if (direct == null) {
            return hidden ? HIDDEN : UNRESOLVED;
        }
        if (isHidden(direct) || direct.stringValue(GraphQLName.class).filter(s -> !s.isEmpty()).isPresent()) {
            // never fall back to reflection when the Java property is ignored, write-only, or renamed
            return HIDDEN;
        }
        return direct;
    }

    private static boolean isHidden(BeanProperty<?, Object> property) {
        return property.isWriteOnly() || isIgnoredOutput(property);
    }

    private static boolean isIgnoredOutput(BeanProperty<?, ?> property) {
        return property.hasAnnotation(GraphQLIgnore.class)
                && property.booleanValue(GraphQLIgnore.class, "output").orElse(true);
    }

    private static @Nullable Object unwrap(@Nullable Object value) {
        if (value instanceof Optional<?> optional) {
            return optional.orElse(null);
        }
        if (value instanceof OptionalInt optionalInt) {
            return optionalInt.isPresent() ? optionalInt.getAsInt() : null;
        }
        if (value instanceof OptionalLong optionalLong) {
            return optionalLong.isPresent() ? optionalLong.getAsLong() : null;
        }
        if (value instanceof OptionalDouble optionalDouble) {
            return optionalDouble.isPresent() ? optionalDouble.getAsDouble() : null;
        }
        return value;
    }

    /**
     * A property whose value is formatted, as its {@code @Format} says.
     *
     * @param property the property
     */
    private record FormattedProperty(BeanProperty<Object, Object> property) {
    }
}
