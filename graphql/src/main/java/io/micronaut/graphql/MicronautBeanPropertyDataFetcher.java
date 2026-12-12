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
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.beans.BeanIntrospector;
import io.micronaut.core.beans.BeanProperty;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.annotation.GraphQLIgnore;
import io.micronaut.graphql.annotation.GraphQLName;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * A GraphQL data fetcher that prefers Micronaut bean introspection before
 * falling back to GraphQL Java's reflective property lookup.
 *
 * <p>The default data fetcher finds the property of a field by the GraphQL name that the
 * introspection gives it. The fetcher of a field that the annotation processor bound to a
 * property, see {@link #reading(String)}, reads that property by its Java name: the processor
 * that named the field need not have named the property as the one that wrote the introspection
 * did, for a class compiled in another module.</p>
 *
 * @param <T> The fetched type
 * @since 1.0
 */
@Internal
public final class MicronautBeanPropertyDataFetcher<T> implements LightDataFetcher<T> {

    private static final MicronautBeanPropertyDataFetcher<Object> INSTANCE = new MicronautBeanPropertyDataFetcher<>(null);
    private static final DataFetcherFactory<Object> FACTORY = environment -> INSTANCE;
    /**
     * The introspected properties of each class by the names of their GraphQL fields: empty for a
     * class without an introspection.
     */
    private static final ClassValue<Map<String, BeanProperty<Object, Object>>> FIELDS = new ClassValue<>() {
        @Override
        protected Map<String, BeanProperty<Object, Object>> computeValue(Class<?> type) {
            return BeanIntrospector.SHARED.findIntrospection(type)
                    .map(MicronautBeanPropertyDataFetcher::fields)
                    .orElse(Map.of());
        }
    };

    /**
     * The readable properties of each class by their Java names: empty for a class without an
     * introspection.
     */
    private static final ClassValue<Map<String, BeanProperty<Object, Object>>> PROPERTIES = new ClassValue<>() {
        @Override
        @SuppressWarnings("unchecked")
        protected Map<String, BeanProperty<Object, Object>> computeValue(Class<?> type) {
            Map<String, BeanProperty<Object, Object>> properties = new HashMap<>();
            BeanIntrospector.SHARED.findIntrospection(type).ifPresent(introspection -> {
                for (BeanProperty<?, Object> property : introspection.getBeanProperties()) {
                    if (!property.isWriteOnly()) {
                        properties.put(property.getName(), (BeanProperty<Object, Object>) property);
                    }
                }
            });
            return Map.copyOf(properties);
        }
    };

    /**
     * The Java name of the property this fetcher reads, or null to find it by the name of the field.
     */
    private final @Nullable String property;

    private MicronautBeanPropertyDataFetcher(@Nullable String property) {
        this.property = property;
    }

    static DataFetcherFactory<Object> factory() {
        return FACTORY;
    }

    /**
     * A data fetcher that reads a field from the property of the given Java name, which the
     * annotation processor bound the field to. A source that has no such property, such as a map,
     * is read as the default data fetcher reads it.
     *
     * @param property the Java name of the property
     * @return the data fetcher
     */
    public static LightDataFetcher<Object> reading(String property) {
        return new MicronautBeanPropertyDataFetcher<>(property);
    }

    @Override
    public @Nullable T get(GraphQLFieldDefinition fieldDefinition, @Nullable Object source, Supplier<DataFetchingEnvironment> environmentSupplier) throws Exception {
        if (source == null) {
            return null;
        }
        String propertyName = fieldDefinition.getName();
        PropertyLookup propertyValue = readProperty(propertyName, source);
        if (propertyValue.resolved()) {
            return (T) propertyValue.value();
        }
        return (T) PropertyDataFetcher.fetching(propertyName).get(fieldDefinition, source, environmentSupplier);
    }

    @Override
    public @Nullable T get(DataFetchingEnvironment environment) throws Exception {
        return get(environment.getFieldDefinition(), environment.getSource(), () -> environment);
    }

    private PropertyLookup readProperty(String propertyName, Object source) {
        if (source instanceof Map<?, ?> map) {
            return map.containsKey(propertyName) ? PropertyLookup.resolved(map.get(propertyName)) : PropertyLookup.unresolved();
        }
        if (this.property != null) {
            BeanProperty<Object, Object> bound = PROPERTIES.get(source.getClass()).get(this.property);
            if (bound != null) {
                return PropertyLookup.resolved(bound.get(source));
            }
        }
        BeanProperty<Object, Object> property = FIELDS.get(source.getClass()).get(propertyName);
        return property == null ? PropertyLookup.unresolved() : PropertyLookup.resolved(property.get(source));
    }

    /**
     * The readable properties of an introspection by the names of their fields, as the schema
     * generator names them: by the {@code @GraphQLName} of the property, or else of the primary
     * constructor's argument of the same name, which is where Kotlin puts it for a {@code val} of a
     * data class; or else by the property's name, which an empty {@code @GraphQLName} keeps too.
     * Write-only properties, and those that {@code @GraphQLIgnore} leaves out of the object type,
     * are not fields.
     */
    @SuppressWarnings("unchecked")
    private static Map<String, BeanProperty<Object, Object>> fields(BeanIntrospection<?> introspection) {
        Map<String, AnnotationMetadata> arguments = new HashMap<>();
        for (Argument<?> argument : introspection.getConstructorArguments()) {
            if (argument.getAnnotationMetadata().hasAnnotation(GraphQLName.class)) {
                arguments.put(argument.getName(), argument.getAnnotationMetadata());
            }
        }
        Map<String, BeanProperty<Object, Object>> fields = new HashMap<>();
        for (BeanProperty<?, Object> property : introspection.getBeanProperties()) {
            if (property.isWriteOnly() || property.hasAnnotation(GraphQLIgnore.class)
                    && property.booleanValue(GraphQLIgnore.class, "output").orElse(true)) {
                continue;
            }
            AnnotationMetadata named = property.hasAnnotation(GraphQLName.class)
                    ? property.getAnnotationMetadata()
                    : arguments.getOrDefault(property.getName(), AnnotationMetadata.EMPTY_METADATA);
            String name = named.stringValue(GraphQLName.class).filter(value -> !value.isEmpty()).orElse(property.getName());
            fields.putIfAbsent(name, (BeanProperty<Object, Object>) property);
        }
        return Map.copyOf(fields);
    }

    private record PropertyLookup(boolean resolved, @Nullable Object value) {

        private static PropertyLookup resolved(@Nullable Object value) {
            return new PropertyLookup(true, value);
        }

        private static PropertyLookup unresolved() {
            return new PropertyLookup(false, null);
        }
    }
}
