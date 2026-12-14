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

import graphql.execution.DataFetcherResult;
import graphql.schema.DataFetcherFactory;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.LightDataFetcher;
import graphql.schema.PropertyDataFetcher;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.beans.BeanIntrospector;
import io.micronaut.core.beans.BeanProperty;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.annotation.GraphQLIgnore;
import io.micronaut.graphql.annotation.GraphQLName;
import io.micronaut.graphql.binding.FormattedValues;
import io.micronaut.graphql.binding.PropertyAccess;
import io.micronaut.graphql.security.GraphQLRolesResolver;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Supplier;

/**
 * A GraphQL data fetcher that prefers Micronaut bean introspection before
 * falling back to GraphQL Java's reflective property lookup for non-introspected types. The access
 * annotations of an introspected property, or of its type, are checked before it is read, as those
 * of a resolver method.
 *
 * @param <T> The fetched type
 * @since 1.0
 */
final class MicronautBeanPropertyDataFetcher<T> implements LightDataFetcher<T> {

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

    private final @Nullable GraphQLRolesResolver rolesResolver;

    private MicronautBeanPropertyDataFetcher(@Nullable GraphQLRolesResolver rolesResolver) {
        this.rolesResolver = rolesResolver;
    }

    /**
     * @param rolesResolver finds the roles of a request's user, for the access annotations of
     *                      properties, or {@code null} if no bean does, which denies a property
     *                      with an access annotation to every user
     * @return the factory of the fetcher
     */
    static DataFetcherFactory<Object> factory(@Nullable GraphQLRolesResolver rolesResolver) {
        MicronautBeanPropertyDataFetcher<Object> fetcher = new MicronautBeanPropertyDataFetcher<>(rolesResolver);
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
        Object propertyValue = readIntrospectedProperty(propertyName, source, environmentSupplier);
        if (propertyValue instanceof DataFetcherResult<?>) {
            // denied by the access rule of the property
            return (T) propertyValue;
        }
        if (propertyValue != UNRESOLVED) {
            return (T) unwrap(propertyValue);
        }
        return (T) unwrap(PropertyDataFetcher.fetching(propertyName).get(fieldDefinition, source, environmentSupplier));
    }

    @Override
    public @Nullable T get(DataFetchingEnvironment environment) throws Exception {
        return get(environment.getFieldDefinition(), environment.getSource(), () -> environment);
    }

    /**
     * @return the value of the property, {@link #UNRESOLVED} when the type is not introspected or
     * has no such property, or a result with the error when the user may not read it
     */
    private @Nullable Object readIntrospectedProperty(String propertyName, Object source,
                                                      Supplier<DataFetchingEnvironment> environmentSupplier) {
        IntrospectedFields introspected = FIELDS.get(source.getClass());
        IntrospectedField field = introspected.fields().get(propertyName);
        if (field != null) {
            PropertyAccess access = field.access();
            if (access != null) {
                DataFetcherResult<Object> denied = access.check(rolesResolver, environmentSupplier.get());
                if (denied != null) {
                    return denied;
                }
            }
            Object value = field.property().get(source);
            // a date, a time or a number in the format of its @Format
            return field.formatted() ? FormattedValues.format(value, field.property().getAnnotationMetadata(), ConversionService.SHARED) : value;
        }
        return introspected.blocked().contains(propertyName) ? null : UNRESOLVED;
    }

    /**
     * The readable properties of an introspection by the names of their fields, as the schema
     * generator names them: by the {@code @GraphQLName} of the property, or else of the primary
     * constructor's argument of the same name, which is where Kotlin puts it for a {@code val} of a
     * data class; or else by the property's name, which an empty {@code @GraphQLName} keeps too.
     * Write-only properties, those that {@code @GraphQLIgnore} leaves out of the object type, and
     * the original Java names of renamed properties are recorded as blocked so they never fall back
     * to reflection. A property named for a field with {@code @GraphQLName} takes precedence over
     * one whose Java name is the field's. Each property keeps the access rule of its access
     * annotations, or of the type's, if it has one, and whether its value is formatted as its
     * {@code @Format} says.
     */
    @SuppressWarnings("unchecked")
    private static IntrospectedFields fields(BeanIntrospection<?> introspection) {
        Map<String, AnnotationMetadata> arguments = new HashMap<>();
        for (Argument<?> argument : introspection.getConstructorArguments()) {
            if (argument.getAnnotationMetadata().hasAnnotation(GraphQLName.class)) {
                arguments.put(argument.getName(), argument.getAnnotationMetadata());
            }
        }
        Map<String, IntrospectedField> fields = new HashMap<>();
        // a property that @GraphQLName names for a field reads it, whatever property has that
        // name in Java and in whichever order the introspection lists them
        Map<String, IntrospectedField> plain = new HashMap<>();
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
            PropertyAccess access = PropertyAccess.of(property.getAnnotationMetadata(), introspection.getAnnotationMetadata());
            (explicit != null ? fields : plain).putIfAbsent(name,
                    new IntrospectedField((BeanProperty<Object, Object>) property, access,
                            FormattedValues.isFormatted(property.getAnnotationMetadata())));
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

    /**
     * The fields of a class that its introspection reads.
     *
     * @param fields  the readable properties by the names of their fields
     * @param blocked the names that read nothing and never fall back to reflection
     */
    private record IntrospectedFields(Map<String, IntrospectedField> fields, Set<String> blocked) {
        private static final IntrospectedFields NONE = new IntrospectedFields(Map.of(), Set.of());
    }

    /**
     * A property that a field reads.
     *
     * @param property  the property
     * @param access    its access rule, or {@code null} if it has none
     * @param formatted whether its value is formatted as its {@code @Format} says
     */
    private record IntrospectedField(BeanProperty<Object, Object> property, @Nullable PropertyAccess access, boolean formatted) {
    }
}
