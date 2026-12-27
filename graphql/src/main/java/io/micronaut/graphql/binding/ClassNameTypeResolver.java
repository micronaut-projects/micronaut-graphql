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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Resolves the object type of a value of an interface or union type from the value's class: the
 * object type that the annotation processor recorded for the class in the generated class of a
 * module, see {@link GeneratedGraphQLModule#typeNames()}, or else the one named by the class's
 * {@link GraphQLName}, or by its simple name, searching up through its superclasses and
 * implemented interfaces, each looked up in the processor's table before its name is read from
 * the class. The types of the platform and of the languages, such as {@code java.lang.Record},
 * {@code java.io.Serializable} or {@code kotlin.Any}, are not searched, so a value never resolves
 * to a schema type that happens to share their name. A map value names its type with a
 * {@code __typename} entry.
 *
 * <p>An instance belongs to one schema: it remembers the object type each class resolved to.</p>
 *
 * @since 6.0.0
 */
final class ClassNameTypeResolver implements TypeResolver {

    private static final Logger LOG = LoggerFactory.getLogger(ClassNameTypeResolver.class);

    private static final String[] PLATFORM_PACKAGES = {"java.", "javax.", "jdk.", "sun.", "kotlin.", "groovy.", "scala.", "io.micronaut.aop."};

    /**
     * The name of the GraphQL type of each class that no module's table lists, read from the class,
     * which does not depend on the schema.
     */
    private static final ClassValue<String> NAMES = new ClassValue<>() {
        @Override
        protected String computeValue(Class<?> type) {
            return reflectiveTypeName(type);
        }
    };

    /**
     * The object type of each class the processor recorded, by binary class name.
     */
    private final Map<String, String> typeNames;

    /**
     * The name of the object type that the values of each class resolved to.
     */
    private final Map<Class<?>, String> resolved = new ConcurrentHashMap<>();

    /**
     * @param typeNames the object type of each class, by binary class name
     */
    ClassNameTypeResolver(Map<String, String> typeNames) {
        this.typeNames = Map.copyOf(typeNames);
    }

    /**
     * @param modules the modules on the classpath
     * @return a resolver with the object types that their generated classes record
     */
    static ClassNameTypeResolver of(List<GraphQLModules> modules) {
        return new ClassNameTypeResolver(typeNames(modules));
    }

    /**
     * Merges the tables of the modules. A class that two modules map to different object types,
     * which they can only do when their schemas bind it to different types, is left out: which one
     * a value of the class has cannot be told from the class, and it is resolved from the class's
     * own name, as it is in a module compiled without the table. The result does not depend on the
     * order of the modules, and a schema that only binds the class to concrete fields still starts.
     *
     * @param modules the modules on the classpath
     * @return the object type of each class, by binary class name
     */
    static Map<String, String> typeNames(List<GraphQLModules> modules) {
        Map<String, String> names = new HashMap<>();
        Set<String> conflicting = new HashSet<>();
        for (GraphQLModules module : modules) {
            for (String line : module.generated().typeNames()) {
                int equals = line.indexOf('=');
                if (equals <= 0 || equals == line.length() - 1) {
                    continue;
                }
                String className = line.substring(0, equals);
                String typeName = line.substring(equals + 1);
                String previous = names.putIfAbsent(className, typeName);
                if (previous != null && !previous.equals(typeName)) {
                    conflicting.add(className);
                }
            }
        }
        if (!conflicting.isEmpty()) {
            if (LOG.isDebugEnabled()) {
                LOG.debug("The GraphQL modules map the classes {} to different object types: their values are resolved from"
                        + " the names of the classes", new TreeSet<>(conflicting));
            }
            names.keySet().removeAll(conflicting);
        }
        return names;
    }

    @Override
    public @Nullable GraphQLObjectType getType(TypeResolutionEnvironment environment) {
        Object object = environment.getObject();
        GraphQLSchema schema = environment.getSchema();
        if (object instanceof Map<?, ?> map && map.get("__typename") instanceof String name) {
            return schema.getObjectType(name);
        }
        Class<?> valueType = object.getClass();
        String known = resolved.get(valueType);
        if (known != null) {
            GraphQLObjectType objectType = objectType(schema, known);
            if (objectType != null) {
                return objectType;
            }
        }
        GraphQLObjectType objectType = resolve(schema, valueType);
        if (objectType != null) {
            resolved.put(valueType, objectType.getName());
        }
        return objectType;
    }

    private @Nullable GraphQLObjectType resolve(GraphQLSchema schema, Class<?> valueType) {
        for (Class<?> type = valueType; type != null && type != Object.class; type = type.getSuperclass()) {
            // a platform class, such as a JDK proxy class, can still implement interfaces of the application
            GraphQLObjectType objectType = isPlatformType(type) ? null : objectType(schema, typeName(type));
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

    private @Nullable GraphQLObjectType resolveInterfaces(GraphQLSchema schema, Class<?>[] interfaces) {
        for (Class<?> iface : interfaces) {
            if (isPlatformType(iface)) {
                continue;
            }
            GraphQLObjectType objectType = objectType(schema, typeName(iface));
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
     * @return the object type of the name, if the schema has one: a class or interface can share
     * the name of an interface or union of the schema, such as the sealed interface of a union,
     * which is searched past
     */
    private static @Nullable GraphQLObjectType objectType(GraphQLSchema schema, String name) {
        return schema.getType(name) instanceof GraphQLObjectType objectType ? objectType : null;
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
     * @return the name of the GraphQL type it maps to: the object type that a module's table
     * records for it, or else the name read from the class
     */
    String typeName(Class<?> type) {
        String recorded = typeNames.get(type.getName());
        return recorded != null ? recorded : NAMES.get(type);
    }

    /**
     * @param type a Java type
     * @return the name of the GraphQL type it maps to, read from the class: that of its
     * {@link GraphQLName}, through its bean introspection or else its annotation, or else its
     * simple name
     */
    static String reflectiveTypeName(Class<?> type) {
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
