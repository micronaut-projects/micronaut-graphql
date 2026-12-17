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
import io.micronaut.graphql.annotation.GraphQLFormatLocale;
import io.micronaut.graphql.annotation.GraphQLIgnore;
import io.micronaut.graphql.annotation.GraphQLName;
import io.micronaut.graphql.binding.FormattedValues;
import io.micronaut.graphql.binding.PropertyAccess;
import io.micronaut.graphql.security.GraphQLRolesResolver;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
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
     * The introspected readable fields of each class, which are none if the class has no bean
     * introspection.
     */
    private static final ClassValue<IntrospectedFields> FIELDS = new ClassValue<>() {
        @Override
        protected IntrospectedFields computeValue(Class<?> type) {
            return BeanIntrospector.SHARED.findIntrospection(type)
                    .map(MicronautBeanPropertyDataFetcher::fields)
                    .orElseGet(() -> new IntrospectedFields(Map.of(), Set.of(), false, new ConcurrentHashMap<>()));
        }
    };
    private static final Logger LOG = LoggerFactory.getLogger(MicronautBeanPropertyDataFetcher.class);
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
            FormattedValues.Formatting formatting = field.formatting();
            return formatting != null ? FormattedValues.format(value, formatting, ConversionService.SHARED) : value;
        }
        if (introspected.blocked().contains(propertyName)) {
            return null;
        }
        // read otherwise without the introspection, which would not check an access annotation
        PropertyAccess denied = introspected.denied(source.getClass(), propertyName);
        return denied != null ? denied.check(rolesResolver, environmentSupplier.get()) : UNRESOLVED;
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
            AnnotationMetadata metadata = argument.getAnnotationMetadata();
            if (metadata.hasAnnotation(GraphQLName.class) || FormattedValues.isFormatted(metadata)
                    || metadata.hasAnnotation(GraphQLFormatLocale.class)) {
                arguments.put(argument.getName(), metadata);
            }
        }
        Class<?> type = introspection.getBeanType();
        Map<String, IntrospectedField> fields = new HashMap<>();
        // a property that @GraphQLName names for a field reads it, whatever property has that
        // name in Java and in whichever order the introspection lists them
        Map<String, IntrospectedField> plain = new HashMap<>();
        Set<String> blocked = new HashSet<>();
        for (BeanProperty<?, Object> property : introspection.getBeanProperties()) {
            AnnotationMetadata argument = arguments.getOrDefault(property.getName(), AnnotationMetadata.EMPTY_METADATA);
            AnnotationMetadata named = property.hasAnnotation(GraphQLName.class) ? property.getAnnotationMetadata() : argument;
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
            // the introspection decides it, by a rule that permits everyone, or as the annotation
            // processor checked, so nothing is to be looked for by reflection
            if (access == null && !PropertyAccess.isDecided(property.getAnnotationMetadata(), introspection.getAnnotationMetadata())) {
                access = restricted(type, property.getName(), "its introspection does not carry the annotation");
            }
            (explicit != null ? fields : plain).putIfAbsent(name,
                    new IntrospectedField((BeanProperty<Object, Object>) property, access, formatting(property, argument)));
        }
        plain.forEach(fields::putIfAbsent);
        return new IntrospectedFields(Map.copyOf(fields), Set.copyOf(blocked), true, new ConcurrentHashMap<>());
    }

    /**
     * @return the rule that denies the property to every user if an access annotation that the
     * introspection may not carry restricts it, which is looked for by reflection, or if that
     * cannot be told, as the reflection metadata of the type is missing; otherwise {@code null}
     */
    private static @Nullable PropertyAccess restricted(Class<?> type, String propertyName, String reason) {
        try {
            return PropertyAccess.isRestricted(type, propertyName) ? denied(type, propertyName, reason) : null;
        } catch (LinkageError e) {
            LOG.warn("The property {} of {} may have an access annotation that its introspection does not carry, which cannot be"
                    + " looked for as {} is not registered for reflection: it is denied to every user. Compile the type with"
                    + " micronaut-graphql-processor, which checks the annotations at compile time, or register it for reflection",
                    propertyName, type.getName(), type.getName());
            return PropertyAccess.denyAll();
        }
    }

    /**
     * A property whose access annotation the introspection does not carry is denied to every
     * user, rather than read unchecked.
     */
    private static PropertyAccess denied(Class<?> type, String propertyName, String reason) {
        LOG.warn("The property {} of {} has an access annotation, which cannot be checked as {}: it is denied to every user."
                + " Introspect the type with its annotation metadata and the property", propertyName, type.getName(), reason);
        return PropertyAccess.denyAll();
    }

    /**
     * The format of a property, read once: its own {@code @Format} and {@code @GraphQLFormatLocale},
     * or else those of the primary constructor's argument of the same name, which is where Kotlin
     * puts them for a {@code val} of a data class.
     */
    private static FormattedValues.@Nullable Formatting formatting(BeanProperty<?, ?> property, AnnotationMetadata argument) {
        return FormattedValues.Formatting.of(property.getAnnotationMetadata(), argument);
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
     * @param fields       the readable properties by the names of their fields
     * @param blocked      the names that read nothing and never fall back to reflection
     * @param introspected whether the class has a bean introspection
     * @param unresolved   for each name of a field that the introspection does not read, the rule
     *                     that denies it, when a property of that name has an access annotation
     */
    private record IntrospectedFields(Map<String, IntrospectedField> fields, Set<String> blocked, boolean introspected,
                                      Map<String, Optional<PropertyAccess>> unresolved) {

        /**
         * @param type         the class
         * @param propertyName the name of a field that the introspection does not read
         * @return the rule that denies the field to every user, if a property of its name has an
         * access annotation, or {@code null}
         */
        @Nullable PropertyAccess denied(Class<?> type, String propertyName) {
            // the fields of a schema bound the map
            return unresolved.computeIfAbsent(propertyName, name -> Optional.ofNullable(restricted(type, name,
                    introspected ? "its introspection does not include the property" : "it is not introspected"))).orElse(null);
        }
    }

    /**
     * A property that a field reads.
     *
     * @param property   the property
     * @param access     its access rule, or {@code null} if it has none
     * @param formatting the format of its value, or {@code null} if it is not formatted
     */
    private record IntrospectedField(BeanProperty<Object, Object> property, @Nullable PropertyAccess access,
                                     FormattedValues.@Nullable Formatting formatting) {
    }
}
