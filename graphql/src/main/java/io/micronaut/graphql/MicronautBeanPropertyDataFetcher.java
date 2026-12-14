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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Supplier;

/**
 * A GraphQL data fetcher that prefers Micronaut bean introspection before
 * falling back to GraphQL Java's reflective property lookup for non-introspected types.
 *
 * <p>In the schema built from the schema and the bindings of the annotation processor, see
 * {@link #factory(ClassLoader)}, a field of a class that the processor bound to a property, in the
 * index it writes, is read from that property, by its Java name: the processor that named the
 * field need not have named the property as the one that wrote the introspection did, for a class
 * compiled in another module. Another field is read from the property that the introspection gives
 * its name.</p>
 *
 * @param <T> The fetched type
 * @since 1.0
 */
@Internal
public final class MicronautBeanPropertyDataFetcher<T> implements LightDataFetcher<T> {

    /**
     * The index of the property that the annotation processor bound each field of a class to:
     * {@code class#field=property} lines.
     */
    static final String FIELD_PROPERTIES_INDEX = "META-INF/micronaut/graphql/field-properties";

    private static final MicronautBeanPropertyDataFetcher<Object> UNBOUND = new MicronautBeanPropertyDataFetcher<>(Map.of());
    /**
     * The introspected readable fields of each class, or {@link IntrospectedFields#NONE} if the
     * class has no bean introspection.
     */
    private static final ClassValue<IntrospectedFields> FIELDS = new ClassValue<>() {
        @Override
        protected IntrospectedFields computeValue(Class<?> type) {
            return BeanIntrospector.SHARED.findIntrospection(type)
                    .map(MicronautBeanPropertyDataFetcher::fields)
                    .orElse(IntrospectedFields.NONE);
        }
    };
    private static final Object UNRESOLVED = new Object();

    /**
     * The property that the annotation processor bound each field to, by field, by the name of
     * the class it is read from.
     */
    private final Map<String, Map<String, String>> boundProperties;
    /**
     * The properties that the fields of each class are bound to, by field: each by the nearest
     * class of the index that binds it, among the class, its superclasses and its interfaces.
     */
    private final ClassValue<Map<String, BeanProperty<Object, Object>>> bound = new ClassValue<>() {
        @Override
        protected Map<String, BeanProperty<Object, Object>> computeValue(Class<?> type) {
            return boundFields(type);
        }
    };

    private MicronautBeanPropertyDataFetcher(Map<String, Map<String, String>> boundProperties) {
        this.boundProperties = boundProperties;
    }

    /**
     * @return the factory of the data fetcher, without the properties the annotation processor bound fields to
     */
    static DataFetcherFactory<Object> factory() {
        return environment -> UNBOUND;
    }

    /**
     * The default data fetcher of the schema built from the schema and the bindings of the
     * annotation processor, which reads the fields it bound to properties from them. Another
     * schema, such as one that the application builds itself, need not name its fields as the
     * processor did, so it is not given it.
     *
     * @param classLoader the class loader to read the index of the annotation processor from
     * @return the factory of the data fetcher, which reads the fields of the index from their properties
     */
    public static DataFetcherFactory<Object> factory(ClassLoader classLoader) {
        Map<String, Map<String, String>> properties = boundProperties(classLoader);
        if (properties.isEmpty()) {
            return factory();
        }
        MicronautBeanPropertyDataFetcher<Object> fetcher = new MicronautBeanPropertyDataFetcher<>(properties);
        return environment -> fetcher;
    }

    /**
     * @param properties the property that each field is bound to, by field, by the name of the class it is read from
     * @return the factory of the data fetcher, which reads these fields from their properties
     */
    static DataFetcherFactory<Object> factory(Map<String, Map<String, String>> properties) {
        MicronautBeanPropertyDataFetcher<Object> fetcher = new MicronautBeanPropertyDataFetcher<>(Map.copyOf(properties));
        return environment -> fetcher;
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

    private @Nullable Object readIntrospectedProperty(String propertyName, Object source) {
        Class<?> type = source.getClass();
        BeanProperty<Object, Object> boundProperty = boundProperties.isEmpty() ? null : bound.get(type).get(propertyName);
        if (boundProperty != null) {
            return boundProperty.get(source);
        }
        IntrospectedFields introspected = FIELDS.get(type);
        BeanProperty<Object, Object> property = introspected.fields().get(propertyName);
        if (property != null) {
            return property.get(source);
        }
        return introspected.blocked().contains(propertyName) ? null : UNRESOLVED;
    }

    /**
     * The properties that the fields of a class are bound to, each by the nearest class of the
     * index that binds it: the class itself, else its superclasses, nearest first, else its
     * interfaces, breadth first. A property is read through the introspection of the class, or,
     * if that has no such property, through the introspection of that class of the index.
     */
    private Map<String, BeanProperty<Object, Object>> boundFields(Class<?> type) {
        Map<String, BeanProperty<Object, Object>> own = readable(BeanIntrospector.SHARED.findIntrospection(type));
        Map<String, BeanProperty<Object, Object>> fields = new HashMap<>();
        for (Class<?> indexed : indexedHierarchy(type)) {
            // the introspection of the class of the index, for a property that the class's own
            // introspection lacks, such as one that its includes leave out
            Map<String, BeanProperty<Object, Object>> inherited = indexed == type ? Map.of()
                    : readable(BeanIntrospector.SHARED.findIntrospection(indexed));
            boundProperties.get(indexed.getName()).forEach((field, property) -> {
                BeanProperty<Object, Object> read = own.get(property);
                if (read == null) {
                    read = inherited.get(property);
                }
                if (read != null) {
                    fields.putIfAbsent(field, read);
                }
            });
        }
        return Map.copyOf(fields);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, BeanProperty<Object, Object>> readable(Optional<? extends BeanIntrospection<?>> introspection) {
        Map<String, BeanProperty<Object, Object>> readable = new HashMap<>();
        introspection.ifPresent(found -> {
            for (BeanProperty<?, Object> property : found.getBeanProperties()) {
                if (!property.isWriteOnly()) {
                    readable.put(property.getName(), (BeanProperty<Object, Object>) property);
                }
            }
        });
        return readable;
    }

    /**
     * @return the classes of the index among a class, its superclasses and its interfaces, nearest first
     */
    private List<Class<?>> indexedHierarchy(Class<?> type) {
        List<Class<?>> indexed = new ArrayList<>();
        for (Class<?> superclass = type; superclass != null && superclass != Object.class; superclass = superclass.getSuperclass()) {
            if (boundProperties.containsKey(superclass.getName())) {
                indexed.add(superclass);
            }
        }
        Deque<Class<?>> interfaces = new ArrayDeque<>();
        Set<Class<?>> seen = new HashSet<>();
        for (Class<?> superclass = type; superclass != null; superclass = superclass.getSuperclass()) {
            interfaces.addAll(List.of(superclass.getInterfaces()));
        }
        while (!interfaces.isEmpty()) {
            Class<?> candidate = interfaces.removeFirst();
            if (!seen.add(candidate)) {
                continue;
            }
            if (boundProperties.containsKey(candidate.getName())) {
                indexed.add(candidate);
            }
            interfaces.addAll(List.of(candidate.getInterfaces()));
        }
        return indexed;
    }

    /**
     * Reads the indexes of the annotation processor: a field that modules compiled separately
     * bound to properties of different names is left to the introspection.
     */
    private static Map<String, Map<String, String>> boundProperties(ClassLoader classLoader) {
        Map<String, Map<String, String>> properties = new HashMap<>();
        Set<String> ambiguous = new HashSet<>();
        try {
            Enumeration<URL> indexes = classLoader.getResources(FIELD_PROPERTIES_INDEX);
            while (indexes.hasMoreElements()) {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(indexes.nextElement().openStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        line = line.trim();
                        int hash = line.indexOf('#');
                        int equals = line.indexOf('=', hash + 1);
                        if (line.startsWith("#") || hash <= 0 || equals <= hash + 1) {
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
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to read " + FIELD_PROPERTIES_INDEX, e);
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
     * The readable properties of an introspection by the names of their fields, as the schema
     * generator names them: by the {@code @GraphQLName} of the property, or else of the primary
     * constructor's argument of the same name, which is where Kotlin puts it for a {@code val} of a
     * data class; or else by the property's name, which an empty {@code @GraphQLName} keeps too.
     * Write-only properties, those that {@code @GraphQLIgnore} leaves out of the object type, and
     * the original Java names of renamed properties are recorded as blocked so they never fall back
     * to reflection. A property named for a field with {@code @GraphQLName} takes precedence over
     * one whose Java name is the field's.
     */
    @SuppressWarnings("unchecked")
    private static IntrospectedFields fields(BeanIntrospection<?> introspection) {
        Map<String, AnnotationMetadata> arguments = new HashMap<>();
        for (Argument<?> argument : introspection.getConstructorArguments()) {
            if (argument.getAnnotationMetadata().hasAnnotation(GraphQLName.class)) {
                arguments.put(argument.getName(), argument.getAnnotationMetadata());
            }
        }
        Map<String, BeanProperty<Object, Object>> fields = new HashMap<>();
        // a property that @GraphQLName names for a field reads it, whatever property has that
        // name in Java and in whichever order the introspection lists them
        Map<String, BeanProperty<Object, Object>> plain = new HashMap<>();
        Set<String> blocked = new HashSet<>();
        for (BeanProperty<?, Object> property : introspection.getBeanProperties()) {
            AnnotationMetadata named = property.hasAnnotation(GraphQLName.class)
                    ? property.getAnnotationMetadata()
                    : arguments.getOrDefault(property.getName(), AnnotationMetadata.EMPTY_METADATA);
            String explicit = named.stringValue(GraphQLName.class).filter(value -> !value.isEmpty()).orElse(null);
            String name = explicit != null ? explicit : property.getName();
            if (property.isWriteOnly() || isIgnoredOutput(property)) {
                blocked.add(property.getName());
                blocked.add(name);
                continue;
            }
            if (!name.equals(property.getName())) {
                blocked.add(property.getName());
            }
            (explicit != null ? fields : plain).putIfAbsent(name, (BeanProperty<Object, Object>) property);
        }
        plain.forEach(fields::putIfAbsent);
        return new IntrospectedFields(Map.copyOf(fields), Set.copyOf(blocked));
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

    private record IntrospectedFields(Map<String, BeanProperty<Object, Object>> fields, Set<String> blocked) {
        private static final IntrospectedFields NONE = new IntrospectedFields(Map.of(), Set.of());
    }
}
