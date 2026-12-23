/*
 * Copyright 2017-2020 original authors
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

import graphql.schema.DataFetchingEnvironment;
import io.micronaut.context.BeanContext;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.context.processor.ExecutableMethodProcessor;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.annotation.GraphQLError;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.ExecutableMethod;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Finds the {@link GraphQLError} methods of beans when the application starts, from the metadata
 * that Micronaut computes at compile time, and calls them without reflection.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Singleton
@RequiresGraphQL
@Internal
final class GraphQLErrorMethods implements ExecutableMethodProcessor<GraphQLError> {

    private final BeanContext beanContext;
    private final List<GraphQLErrorMapper.Handler> handlers = new CopyOnWriteArrayList<>();
    private volatile boolean environments;

    GraphQLErrorMethods(BeanContext beanContext) {
        this.beanContext = beanContext;
    }

    @Override
    public <B> void process(BeanDefinition<B> beanDefinition, ExecutableMethod<B, ?> method) {
        Argument<?>[] arguments = method.getArguments();
        if (arguments.length == 0 || !Throwable.class.isAssignableFrom(arguments[0].getType())) {
            throw invalid(method, "its first parameter must be the exception it handles");
        }
        Class<?> returnType = method.getReturnType().getType();
        if (!graphql.GraphQLError.class.isAssignableFrom(returnType) && !Collection.class.isAssignableFrom(returnType)) {
            throw invalid(method, "it must return a graphql.GraphQLError or a list of them");
        }
        if (Collection.class.isAssignableFrom(returnType)) {
            Argument<?>[] elementTypes = method.getReturnType().asArgument().getTypeParameters();
            Class<?> elementType = elementTypes.length == 1 ? elementTypes[0].getType() : Object.class;
            // a raw collection, or one of Object, is checked as the method returns it
            if (elementType != Object.class && !graphql.GraphQLError.class.isAssignableFrom(elementType)) {
                throw invalid(method, "it must return a graphql.GraphQLError or a list of them, not a collection of "
                        + elementType.getName());
            }
        }
        for (int i = 1; i < arguments.length; i++) {
            Class<?> type = arguments[i].getType();
            if (type == DataFetchingEnvironment.class) {
                environments = true;
            } else if (type != graphql.GraphQLError.class) {
                throw invalid(method, "a parameter after the exception can only be the DataFetchingEnvironment or the graphql.GraphQLError");
            }
        }
        handlers.add(new MethodHandler<>(beanContext, beanDefinition, method));
    }

    /**
     * @return the handlers of the methods that were found
     */
    List<GraphQLErrorMapper.Handler> handlers() {
        return handlers;
    }

    /**
     * @return whether a method takes the environment of the field that failed
     */
    boolean needsEnvironments() {
        return environments;
    }

    private static ConfigurationException invalid(ExecutableMethod<?, ?> method, String reason) {
        return new ConfigurationException("The @GraphQLError method " + method.getDeclaringType().getName() + "."
                + method.getMethodName() + " is invalid: " + reason);
    }

    /**
     * Calls a {@link GraphQLError} method.
     *
     * @param <B> the type of the bean
     */
    private static final class MethodHandler<B> implements GraphQLErrorMapper.Handler {
        private final BeanContext beanContext;
        private final BeanDefinition<B> beanDefinition;
        private final ExecutableMethod<B, ?> method;
        private final Class<?> type;

        MethodHandler(BeanContext beanContext, BeanDefinition<B> beanDefinition, ExecutableMethod<B, ?> method) {
            this.beanContext = beanContext;
            this.beanDefinition = beanDefinition;
            this.method = method;
            this.type = method.getArguments()[0].getType();
        }

        @Override
        public Class<?> type() {
            return type;
        }

        @Override
        public @Nullable List<graphql.GraphQLError> handle(Throwable exception, graphql.GraphQLError error,
                                                           @Nullable DataFetchingEnvironment environment) {
            Argument<?>[] arguments = method.getArguments();
            Object[] values = new Object[arguments.length];
            values[0] = exception;
            for (int i = 1; i < arguments.length; i++) {
                values[i] = arguments[i].getType() == DataFetchingEnvironment.class ? environment : error;
            }
            Object result = method.invoke(beanContext.getBean(beanDefinition), values);
            if (result == null) {
                return null;
            }
            if (result instanceof graphql.GraphQLError single) {
                return List.of(single);
            }
            List<graphql.GraphQLError> errors = new ArrayList<>();
            for (Object item : (Collection<?>) result) {
                if (item instanceof graphql.GraphQLError graphQLError) {
                    errors.add(graphQLError);
                } else {
                    // the failure of the field is not dropped for an element that is not an error
                    throw new IllegalStateException("The @GraphQLError method " + method.getDeclaringType().getName() + "."
                            + method.getMethodName() + " returned " + (item == null ? "null" : "a " + item.getClass().getName())
                            + " among its errors: it must return a graphql.GraphQLError or a list of them");
                }
            }
            return errors;
        }
    }
}
