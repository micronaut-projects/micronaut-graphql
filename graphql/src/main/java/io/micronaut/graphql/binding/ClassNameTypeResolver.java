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
import graphql.schema.TypeResolver;
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.beans.BeanIntrospector;
import io.micronaut.graphql.annotation.GraphQLName;
import org.jspecify.annotations.Nullable;

import java.util.Map;

/**
 * Resolves the object type of a value of an interface or union type from the value's class: the
 * object type named by the class's {@link GraphQLName}, or by its simple name, searching up
 * through its superclasses. A map value names its type with a {@code __typename} entry.
 *
 * @since 6.0.0
 */
final class ClassNameTypeResolver implements TypeResolver {

    static final ClassNameTypeResolver INSTANCE = new ClassNameTypeResolver();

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
        if (object instanceof Map<?, ?> map && map.get("__typename") instanceof String name) {
            return environment.getSchema().getObjectType(name);
        }
        for (Class<?> type = object.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            GraphQLObjectType objectType = environment.getSchema().getObjectType(NAMES.get(type));
            if (objectType != null) {
                return objectType;
            }
        }
        return null;
    }

    /**
     * @param type a Java type
     * @return the name of the GraphQL type it maps to
     */
    static String typeName(Class<?> type) {
        return BeanIntrospector.SHARED.findIntrospection(type)
                .flatMap(introspection -> ((BeanIntrospection<?>) introspection).stringValue(GraphQLName.class))
                .orElseGet(type::getSimpleName);
    }
}
