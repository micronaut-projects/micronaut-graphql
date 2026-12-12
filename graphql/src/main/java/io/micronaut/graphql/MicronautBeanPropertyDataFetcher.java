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
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.beans.BeanIntrospector;
import io.micronaut.core.beans.BeanProperty;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.annotation.GraphQLIgnore;
import io.micronaut.graphql.annotation.GraphQLName;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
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
     * The {@code @Name} of MicroProfile GraphQL, by name: this module does not depend on its API.
     */
    private static final String MICROPROFILE_NAME = "org.eclipse.microprofile.graphql.Name";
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
     * The readable properties of an introspection by the names of their fields, as the schema
     * generator names them: by the {@code @GraphQLName} of the property, or else of the primary
     * constructor's argument of the same name, which is where Kotlin puts it for a {@code val} of a
     * data class; or else by the property's name, which an empty {@code @GraphQLName} keeps too.
     * Write-only properties, and those that {@code @GraphQLIgnore} leaves out of the object type,
     * are not fields.
     *
     * <p>A property is also found by the {@code @Name} of MicroProfile GraphQL and by its Java
     * name, unless another property has that name: whether the schema names a field by
     * {@code @Name} depends on whether the mappers of Micronaut GraphQL for MicroProfile were with
     * the processor that generated it, which need not be the one that wrote the introspection of a
     * class compiled apart, in a dependency.</p>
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
        List<BeanProperty<Object, Object>> readable = new ArrayList<>();
        for (BeanProperty<?, Object> property : introspection.getBeanProperties()) {
            if (property.isWriteOnly() || property.hasAnnotation(GraphQLIgnore.class)
                    && property.booleanValue(GraphQLIgnore.class, "output").orElse(true)) {
                continue;
            }
            readable.add((BeanProperty<Object, Object>) property);
            AnnotationMetadata named = property.hasAnnotation(GraphQLName.class)
                    ? property.getAnnotationMetadata()
                    : arguments.getOrDefault(property.getName(), AnnotationMetadata.EMPTY_METADATA);
            String name = named.stringValue(GraphQLName.class).filter(value -> !value.isEmpty()).orElse(property.getName());
            fields.putIfAbsent(name, (BeanProperty<Object, Object>) property);
        }
        // the other names of a property, after the names of all of them, which they never replace
        for (BeanProperty<Object, Object> property : readable) {
            property.stringValue(MICROPROFILE_NAME).filter(value -> !value.isEmpty())
                    .ifPresent(name -> fields.putIfAbsent(name, property));
            fields.putIfAbsent(property.getName(), property);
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
