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

import graphql.TypeResolutionEnvironment;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import graphql.schema.TypeResolver;
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.beans.BeanIntrospector;
import io.micronaut.graphql.annotation.GraphQLName;
import org.jspecify.annotations.Nullable;

import java.util.Map;

/**
 * Resolves the object type of a value of an interface or union type from the value's class: the
 * object type named by the class's {@link GraphQLName}, or by its simple name, searching up
 * through its superclasses and implemented interfaces. The types of the platform and of the
 * languages, such as {@code java.lang.Record}, {@code java.io.Serializable} or
 * {@code kotlin.Any}, are not searched, so a value never resolves to a schema type that happens
 * to share their name. A map value names its type with a {@code __typename} entry.
 *
 * @since 6.0.0
 */
final class ClassNameTypeResolver implements TypeResolver {

    static final ClassNameTypeResolver INSTANCE = new ClassNameTypeResolver();

    private static final String[] PLATFORM_PACKAGES = {"java.", "javax.", "jdk.", "sun.", "kotlin.", "groovy.", "scala.", "io.micronaut.aop."};

    private static final ClassValue<String> NAMES = new ClassValue<>() {
        @Override
        protected String computeValue(Class<?> type) {
            return typeName(type);
        }
    };

    private ClassNameTypeResolver() {
    }

    @Override
    public @Nullable GraphQLObjectType getType(TypeResolutionEnvironment environment) {
        Object object = environment.getObject();
        GraphQLSchema schema = environment.getSchema();
        if (object instanceof Map<?, ?> map && map.get("__typename") instanceof String name) {
            return schema.getObjectType(name);
        }
        for (Class<?> type = object.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            // a platform class, such as a JDK proxy class, can still implement interfaces of the application
            GraphQLObjectType objectType = objectType(schema, type);
            if (objectType != null) {
                return objectType;
            }
            GraphQLObjectType ifaceType = resolveInterfaces(schema, type.getInterfaces());
            if (ifaceType != null) {
                return ifaceType;
            }
        }
        return null;
    }

    private static @Nullable GraphQLObjectType objectType(GraphQLSchema schema, Class<?> type) {
        return isPlatformType(type) ? null : schema.getObjectType(NAMES.get(type));
    }

    private static @Nullable GraphQLObjectType resolveInterfaces(GraphQLSchema schema, Class<?>[] interfaces) {
        for (Class<?> iface : interfaces) {
            GraphQLObjectType objectType = objectType(schema, iface);
            if (objectType != null) {
                return objectType;
            }
            GraphQLObjectType nested = resolveInterfaces(schema, iface.getInterfaces());
            if (nested != null) {
                return nested;
            }
        }
        return null;
    }

    /**
     * @param type a class or interface
     * @return whether it belongs to the platform or to a language runtime, rather than to the
     * application, such as {@code java.lang.Record}, {@code java.lang.Enum} or
     * {@code java.io.Serializable}
     */
    static boolean isPlatformType(Class<?> type) {
        String name = type.getName();
        for (String prefix : PLATFORM_PACKAGES) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param type a Java type
     * @return the name of the GraphQL type it maps to
     */
    static String typeName(Class<?> type) {
        String introspected = BeanIntrospector.SHARED.findIntrospection(type)
                .flatMap(introspection -> ((BeanIntrospection<?>) introspection).stringValue(GraphQLName.class)
                        .filter(s -> !s.isEmpty()))
                .orElse(null);
        if (introspected != null) {
            return introspected;
        }
        GraphQLName annotation = type.getAnnotation(GraphQLName.class);
        if (annotation != null && !annotation.value().isEmpty()) {
            return annotation.value();
        }
        return type.getSimpleName();
    }
}
