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

import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import io.micronaut.context.BeanContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.beans.BeanIntrospector;
import io.micronaut.core.beans.BeanProperty;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.annotation.GraphQLName;
import io.micronaut.graphql.binding.InputValue;
import io.micronaut.inject.ExecutableMethod;
import jakarta.inject.Singleton;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.ElementKind;
import jakarta.validation.Path;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.StringJoiner;

/**
 * Reports the constraint violations of a resolver method's arguments as a
 * {@link GraphQLErrorType#BAD_REQUEST} error. Its message lists each violation, prefixed by the
 * path of the argument, and its {@code violations} extension holds them as entries with a
 * {@code path} and a {@code message}. The path names the argument and the input fields as the
 * schema does, by {@code @Argument} and {@code @GraphQLName}, not by their names in Java.
 *
 * @since 6.0.0
 */
@Singleton
@Requires(classes = ConstraintViolationException.class)
final class ConstraintViolationExceptionResolver implements GraphQLExceptionResolver {

    private final BeanContext beanContext;

    ConstraintViolationExceptionResolver(BeanContext beanContext) {
        this.beanContext = beanContext;
    }

    @Override
    public @Nullable GraphQLError resolve(Throwable exception, GraphQLError error) {
        if (!(exception instanceof ConstraintViolationException violationException)) {
            return null;
        }
        List<Map<String, Object>> violations = new ArrayList<>();
        StringJoiner message = new StringJoiner("; ", "Invalid arguments: ", "");
        for (ConstraintViolation<?> violation : violationException.getConstraintViolations()) {
            String path = argumentPath(violation);
            Map<String, Object> entry = new LinkedHashMap<>(2);
            entry.put("path", path);
            entry.put("message", violation.getMessage());
            violations.add(entry);
            message.add(path.isEmpty() ? violation.getMessage() : path + ": " + violation.getMessage());
        }
        return GraphqlErrorBuilder.newError()
                .message(message.toString())
                .errorType(GraphQLErrorType.BAD_REQUEST)
                .path(error.getPath())
                .locations(error.getLocations())
                .extensions(Map.of("violations", violations))
                .build();
    }

    /**
     * @param violation a violation of a resolver method's arguments
     * @return the path from the argument, such as {@code input.title} or
     * {@code input.chapters[0].title}, by the names that the schema gives the argument and the
     * input fields
     */
    private String argumentPath(ConstraintViolation<?> violation) {
        StringBuilder builder = new StringBuilder();
        @Nullable ExecutableMethod<?, ?> method = null;
        Object[] arguments = violation.getExecutableParameters();
        // the value that the node is within, while it can be followed: the argument, then the
        // values of its properties and elements
        @Nullable Object value = null;
        boolean known = false;
        for (Path.Node node : violation.getPropertyPath()) {
            ElementKind kind = node.getKind();
            if (kind == ElementKind.METHOD) {
                method = method(violation.getRootBeanClass(), node);
                continue;
            }
            if (kind == ElementKind.CONSTRUCTOR || kind == ElementKind.RETURN_VALUE || kind == ElementKind.CROSS_PARAMETER) {
                continue;
            }
            // the index or key of an element belongs to the container the previous node names:
            // a node within a list follows the list's node, as in chapters[0].title
            if (node.isInIterable()) {
                builder.append('[');
                if (node.getIndex() != null) {
                    builder.append(node.getIndex());
                } else if (node.getKey() != null) {
                    builder.append(node.getKey());
                }
                builder.append(']');
                value = known ? present(element(value, node)) : null;
                known = value != null;
            }
            // a container element, such as <list element>, and a bean have no name of their own
            if (kind == ElementKind.CONTAINER_ELEMENT || kind == ElementKind.BEAN || node.getName() == null) {
                continue;
            }
            String name = node.getName();
            if (kind == ElementKind.PARAMETER) {
                int index = node.as(Path.ParameterNode.class).getParameterIndex();
                name = argumentName(method, index, name);
                value = arguments != null && index < arguments.length ? present(arguments[index]) : null;
                known = value != null;
            } else if (kind == ElementKind.PROPERTY && known) {
                Object owner = value;
                name = inputFieldName(owner, name);
                value = property(owner, node.getName());
                known = value != null;
            } else {
                known = false;
            }
            if (!builder.isEmpty()) {
                builder.append('.');
            }
            builder.append(name);
        }
        return builder.toString();
    }

    private @Nullable ExecutableMethod<?, ?> method(@Nullable Class<?> beanType, Path.Node node) {
        if (beanType == null || !(node instanceof Path.MethodNode methodNode)) {
            return null;
        }
        Class<?>[] types = methodNode.getParameterTypes().toArray(new Class<?>[0]);
        // the class of an intercepted bean, which validation advice gives, extends the bean's
        for (Class<?> type = beanType; type != null && type != Object.class; type = type.getSuperclass()) {
            Optional<? extends ExecutableMethod<?, ?>> method = beanContext.findExecutableMethod(type, node.getName(), types);
            if (method.isPresent()) {
                return method.get();
            }
        }
        return null;
    }

    /**
     * @return the name of a resolver method's argument in the schema, as the argument is bound
     */
    private static String argumentName(@Nullable ExecutableMethod<?, ?> method, int index, String javaName) {
        if (method == null || index >= method.getArguments().length) {
            return javaName;
        }
        AnnotationMetadata metadata = method.getArguments()[index].getAnnotationMetadata();
        return metadata.stringValue(io.micronaut.graphql.annotation.Argument.class)
                .filter(s -> !s.isEmpty())
                .orElseGet(() -> graphQLName(metadata, javaName));
    }

    /**
     * @return the name of the input field that a property of an input object is bound from: by
     * the {@code @GraphQLName} of the constructor's parameter that sets it, or else of the property
     */
    @SuppressWarnings("unchecked")
    private static String inputFieldName(Object owner, String javaName) {
        Optional<BeanIntrospection<Object>> introspection = BeanIntrospector.SHARED.findIntrospection((Class<Object>) owner.getClass());
        if (introspection.isEmpty()) {
            return javaName;
        }
        for (Argument<?> parameter : introspection.get().getConstructorArguments()) {
            if (parameter.getName().equals(javaName)) {
                return graphQLName(parameter.getAnnotationMetadata(), javaName);
            }
        }
        return introspection.get().getProperty(javaName)
                .map(property -> graphQLName(property.getAnnotationMetadata(), javaName))
                .orElse(javaName);
    }

    @SuppressWarnings("unchecked")
    private static @Nullable Object property(Object owner, String javaName) {
        return BeanIntrospector.SHARED.findIntrospection((Class<Object>) owner.getClass())
                .flatMap(introspection -> introspection.getProperty(javaName))
                .map(property -> present(((BeanProperty<Object, Object>) property).get(owner)))
                .orElse(null);
    }

    private static @Nullable Object element(@Nullable Object container, Path.Node node) {
        if (node.getIndex() != null) {
            int index = node.getIndex();
            if (container instanceof List<?> list) {
                return index < list.size() ? list.get(index) : null;
            }
            if (container instanceof Iterable<?> iterable) {
                Iterator<?> iterator = iterable.iterator();
                for (int i = 0; iterator.hasNext(); i++) {
                    Object next = iterator.next();
                    if (i == index) {
                        return next;
                    }
                }
                return null;
            }
            if (container instanceof Object[] array) {
                return index < array.length ? array[index] : null;
            }
            return null;
        }
        if (node.getKey() != null && container instanceof Map<?, ?> map) {
            return map.get(node.getKey());
        }
        return null;
    }

    /**
     * @return the value, or the value that the input wrappers a resolver method may take it in, an
     * {@link InputValue} or an {@link Optional}, hold, so that the names of the properties within
     * it are those of the input object, rather than of the wrapper
     */
    private static @Nullable Object present(@Nullable Object value) {
        Object present = value;
        while (true) {
            if (present instanceof InputValue<?> input) {
                present = input.orElse(null);
            } else if (present instanceof Optional<?> optional) {
                present = optional.orElse(null);
            } else {
                return present;
            }
        }
    }

    private static String graphQLName(AnnotationMetadata metadata, String javaName) {
        return metadata.stringValue(GraphQLName.class).filter(s -> !s.isEmpty()).orElse(javaName);
    }
}
