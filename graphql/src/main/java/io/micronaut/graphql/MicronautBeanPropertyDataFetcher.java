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
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.beans.BeanIntrospector;
import io.micronaut.core.beans.BeanProperty;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.graphql.annotation.GraphQLIgnore;
import io.micronaut.graphql.annotation.GraphQLName;
import io.micronaut.graphql.binding.FormattedValues;
import io.micronaut.graphql.binding.PropertyAccess;
import io.micronaut.graphql.security.GraphQLRolesResolver;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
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

    private static final Logger LOG = LoggerFactory.getLogger(MicronautBeanPropertyDataFetcher.class);
    private static final Object UNRESOLVED = new Object();
    private static final Object HIDDEN = new Object();
    // per source class, what each field name reads: the fields of a schema bound the maps
    private static final ClassValue<Map<String, Object>> RESOLUTIONS = new ClassValue<>() {
        @Override
        protected Map<String, Object> computeValue(Class<?> type) {
            return new ConcurrentHashMap<>();
        }
    };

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
    @SuppressWarnings("unchecked")
    private @Nullable Object readIntrospectedProperty(String propertyName, Object source,
                                                      Supplier<DataFetchingEnvironment> environmentSupplier) {
        Object resolution = RESOLUTIONS.get(source.getClass()).computeIfAbsent(propertyName,
                name -> resolve(source.getClass(), name));
        if (resolution == UNRESOLVED) {
            return UNRESOLVED;
        }
        if (resolution == HIDDEN) {
            return null;
        }
        if (resolution instanceof RuledProperty ruled) {
            if (ruled.access() != null) {
                DataFetcherResult<Object> denied = ruled.access().check(rolesResolver, environmentSupplier.get());
                if (denied != null) {
                    return denied;
                }
            }
            Object value = ruled.get(source);
            // a date, a time or a number in the format of its @Format
            return ruled.formatted() ? FormattedValues.format(value, ruled.property().getAnnotationMetadata(), ConversionService.SHARED) : value;
        }
        if (resolution instanceof DeniedProperty denied) {
            return denied.access().check(rolesResolver, environmentSupplier.get());
        }
        return ((BeanProperty<Object, Object>) resolution).get(source);
    }

    /**
     * @return the property that the field reads, as a {@link RuledProperty} if it has an access
     * rule or its value is formatted, {@link #HIDDEN} when the field reads nothing, or {@link #UNRESOLVED} when the type is not
     * introspected or has no such property
     */
    private static Object resolve(Class<?> type, String propertyName) {
        BeanIntrospection<?> introspection = BeanIntrospector.SHARED.findIntrospection(type).orElse(null);
        Object property = introspection == null ? UNRESOLVED : resolve(introspection, propertyName);
        if (property instanceof BeanProperty<?, ?> beanProperty) {
            PropertyAccess access = PropertyAccess.of(beanProperty.getAnnotationMetadata(), introspection.getAnnotationMetadata());
            // the introspection decides it, by a rule that permits everyone, or as the annotation
            // processor checked, so nothing is to be looked for by reflection
            if (access == null && !PropertyAccess.isDecided(beanProperty.getAnnotationMetadata(), introspection.getAnnotationMetadata())) {
                DeniedProperty denied = restricted(type, beanProperty.getName(), "its introspection does not carry the annotation");
                if (denied != null) {
                    return denied;
                }
            }
            boolean formatted = FormattedValues.isFormatted(beanProperty.getAnnotationMetadata());
            if (access != null || formatted) {
                return new RuledProperty(beanProperty, access, formatted);
            }
        } else if (property == UNRESOLVED) {
            // read otherwise without the introspection, which would not check the annotation
            DeniedProperty denied = restricted(type, propertyName, introspection == null ? "it is not introspected"
                    : "its introspection does not include the property");
            if (denied != null) {
                return denied;
            }
        }
        return property;
    }

    /**
     * @return the property denied to every user if an access annotation that the introspection may
     * not carry restricts it, which is looked for by reflection, or if that cannot be told, as the
     * reflection metadata of the type is missing; otherwise {@code null}
     */
    private static @Nullable DeniedProperty restricted(Class<?> type, String propertyName, String reason) {
        try {
            return PropertyAccess.isRestricted(type, propertyName) ? denied(type, propertyName, reason) : null;
        } catch (LinkageError e) {
            LOG.warn("The property {} of {} may have an access annotation that its introspection does not carry, which cannot be"
                    + " looked for as {} is not registered for reflection: it is denied to every user. Compile the type with"
                    + " micronaut-graphql-processor, which checks the annotations at compile time, or register it for reflection",
                    propertyName, type.getName(), type.getName());
            return new DeniedProperty(PropertyAccess.denyAll());
        }
    }

    /**
     * A property whose access annotation the introspection does not carry is denied to every
     * user, rather than read unchecked.
     */
    private static DeniedProperty denied(Class<?> type, String propertyName, String reason) {
        LOG.warn("The property {} of {} has an access annotation, which cannot be checked as {}: it is denied to every user."
                + " Introspect the type with its annotation metadata and the property", propertyName, type.getName(), reason);
        return new DeniedProperty(PropertyAccess.denyAll());
    }

    private static Object resolve(BeanIntrospection<?> introspection, String propertyName) {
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
     * A property with an access annotation that cannot be checked, which no user may read.
     *
     * @param access the rule that denies every user
     */
    private record DeniedProperty(PropertyAccess access) {
    }

    /**
     * A property with an access rule, or whose value is formatted as its {@code @Format} says.
     *
     * @param property  the property
     * @param access    its access rule, if it has one
     * @param formatted whether its value is formatted
     */
    private record RuledProperty(BeanProperty<?, ?> property, @Nullable PropertyAccess access, boolean formatted) {

        @SuppressWarnings("unchecked")
        @Nullable Object get(Object source) {
            return ((BeanProperty<Object, Object>) property).get(source);
        }
    }
}
