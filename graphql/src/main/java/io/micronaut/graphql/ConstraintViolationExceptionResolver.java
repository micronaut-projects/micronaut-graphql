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
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.beans.BeanIntrospector;
import io.micronaut.core.beans.BeanProperty;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.annotation.GraphQLName;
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
@Internal
@RequiresGraphQL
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
        ArgumentPath path = new ArgumentPath(violation.getExecutableParameters());
        for (Path.Node node : violation.getPropertyPath()) {
            if (node.getKind() == ElementKind.METHOD) {
                path.method = method(violation.getRootBeanClass(), node);
            } else {
                path.append(node);
            }
        }
        return path.toString();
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
     * @return the name of the input field that a property of an input object is bound from, as the
     * input converter names it: by the {@code @GraphQLName} of the constructor's parameter that
     * sets it, or else of the property
     */
    @SuppressWarnings("unchecked")
    private static String inputFieldName(Object owner, String javaName) {
        Optional<BeanIntrospection<Object>> introspection = BeanIntrospector.SHARED.findIntrospection((Class<Object>) owner.getClass());
        if (introspection.isEmpty()) {
            return javaName;
        }
        String propertyName = introspection.get().getProperty(javaName)
                .map(property -> inputName(property.getAnnotationMetadata(), javaName))
                .orElse(javaName);
        for (Argument<?> parameter : introspection.get().getConstructorArguments()) {
            if (parameter.getName().equals(javaName)) {
                // the property has the name if the parameter has none
                return inputName(parameter.getAnnotationMetadata(), propertyName);
            }
        }
        return propertyName;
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
            return switch (container) {
                case List<?> list -> node.getIndex() < list.size() ? list.get(node.getIndex()) : null;
                case Iterable<?> iterable -> elementAt(iterable.iterator(), node.getIndex());
                case Object[] array -> node.getIndex() < array.length ? array[node.getIndex()] : null;
                case null, default -> null;
            };
        }
        return node.getKey() != null && container instanceof Map<?, ?> map ? map.get(node.getKey()) : null;
    }

    private static @Nullable Object elementAt(Iterator<?> elements, int index) {
        for (int i = 0; i < index && elements.hasNext(); i++) {
            elements.next();
        }
        return elements.hasNext() ? elements.next() : null;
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

    private static String inputName(AnnotationMetadata metadata, String javaName) {
        return metadata.stringValue(GraphQLName.class, "input").filter(s -> !s.isEmpty())
                .orElseGet(() -> graphQLName(metadata, javaName));
    }

    private static String graphQLName(AnnotationMetadata metadata, String javaName) {
        return metadata.stringValue(GraphQLName.class).filter(s -> !s.isEmpty()).orElse(javaName);
    }

    /**
     * The path of a violation, by the names of the schema, built node by node.
     */
    private static final class ArgumentPath {
        private final StringBuilder path = new StringBuilder();
        private final Object @Nullable [] arguments;
        /**
         * The resolver method, once the path names it.
         */
        private @Nullable ExecutableMethod<?, ?> method;
        /**
         * The value that the next node is within, while it can be followed: the argument, then
         * the values of its properties and elements.
         */
        private @Nullable Object value;

        ArgumentPath(Object @Nullable [] arguments) {
            this.arguments = arguments;
        }

        void append(Path.Node node) {
            ElementKind kind = node.getKind();
            if (kind == ElementKind.CONSTRUCTOR || kind == ElementKind.RETURN_VALUE || kind == ElementKind.CROSS_PARAMETER) {
                return;
            }
            // the index or key of an element belongs to the container the previous node names:
            // a node within a list follows the list's node, as in chapters[0].title
            if (node.isInIterable()) {
                appendElement(node);
            }
            // a container element, such as <list element>, and a bean have no name of their own
            if (kind != ElementKind.CONTAINER_ELEMENT && kind != ElementKind.BEAN && node.getName() != null) {
                String name = follow(node, node.getName());
                if (!path.isEmpty()) {
                    path.append('.');
                }
                path.append(name);
            }
        }

        private void appendElement(Path.Node node) {
            path.append('[');
            if (node.getIndex() != null) {
                path.append(node.getIndex());
            } else if (node.getKey() != null) {
                path.append(node.getKey());
            }
            path.append(']');
            value = present(element(value, node));
        }

        /**
         * Moves to the value of an argument or a property.
         *
         * @param node     the node of the argument or the property
         * @param javaName its name in Java
         * @return its name in the schema, or in Java if the value it is a property of is not known
         */
        private String follow(Path.Node node, String javaName) {
            if (node.getKind() == ElementKind.PARAMETER) {
                int index = node.as(Path.ParameterNode.class).getParameterIndex();
                value = arguments != null && index < arguments.length ? present(arguments[index]) : null;
                return argumentName(method, index, javaName);
            }
            Object owner = node.getKind() == ElementKind.PROPERTY ? value : null;
            if (owner == null) {
                value = null;
                return javaName;
            }
            value = property(owner, javaName);
            return inputFieldName(owner, javaName);
        }

        @Override
        public String toString() {
            return path.toString();
        }
    }
}
