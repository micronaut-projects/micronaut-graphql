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
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.annotation.GraphQLName;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * A GraphQL data fetcher that prefers Micronaut bean introspection before
 * falling back to GraphQL Java's reflective property lookup.
 *
 * @param <T> The fetched type
 * @since 1.0
 */
final class MicronautBeanPropertyDataFetcher<T> implements LightDataFetcher<T> {

    private static final MicronautBeanPropertyDataFetcher<Object> INSTANCE = new MicronautBeanPropertyDataFetcher<>();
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

    private MicronautBeanPropertyDataFetcher() {
    }

    static DataFetcherFactory<Object> factory() {
        return FACTORY;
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
        BeanProperty<Object, Object> property = FIELDS.get(source.getClass()).get(propertyName);
        return property == null ? PropertyLookup.unresolved() : PropertyLookup.resolved(property.get(source));
    }

    /**
     * The properties of an introspection by the names of their fields: the {@code @GraphQLName} of
     * the property, or else of the primary constructor's argument of the same name, which is where
     * Kotlin puts it for a {@code val} of a data class, as the schema is generated; or else the
     * property's name.
     */
    @SuppressWarnings("unchecked")
    private static Map<String, BeanProperty<Object, Object>> fields(BeanIntrospection<?> introspection) {
        Map<String, String> argumentNames = new HashMap<>();
        for (Argument<?> argument : introspection.getConstructorArguments()) {
            argument.getAnnotationMetadata().stringValue(GraphQLName.class)
                    .ifPresent(name -> argumentNames.put(argument.getName(), name));
        }
        Map<String, BeanProperty<Object, Object>> fields = new HashMap<>();
        for (BeanProperty<?, Object> property : introspection.getBeanProperties()) {
            String name = property.stringValue(GraphQLName.class)
                    .orElseGet(() -> argumentNames.getOrDefault(property.getName(), property.getName()));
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
