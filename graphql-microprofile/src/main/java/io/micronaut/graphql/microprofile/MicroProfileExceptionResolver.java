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
package io.micronaut.graphql.microprofile;

import graphql.ErrorType;
import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.graphql.GraphQLExceptionResolver;
import io.micronaut.graphql.GraphQLExecutionConfiguration;
import io.micronaut.graphql.StreamErrors;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Shows the message of a checked exception thrown while fetching data, unless
 * {@code graphql.execution.errors.hide-messages-for}, or {@code mp.graphql.hideErrorMessage},
 * lists it, as MicroProfile GraphQL does. An unchecked exception is left to the configuration of
 * Micronaut GraphQL: its message is hidden unless {@code graphql.execution.errors.show-messages-for},
 * or {@code mp.graphql.showErrorMessage}, lists it. A {@code GraphQLException} of MicroProfile
 * GraphQL is a checked exception. An exception that a future wraps, such as one that a resolver
 * gets from {@code Future.get()}, is taken for the one that the future failed with.
 *
 * <p>It runs after the other {@link GraphQLExceptionResolver} beans of the application.</p>
 *
 * @since 6.0.0
 */
@Singleton
@Internal
@Requires(classes = GraphQLExceptionResolver.class)
final class MicroProfileExceptionResolver implements GraphQLExceptionResolver {

    private final GraphQLExecutionConfiguration.ErrorsConfiguration errors;

    /**
     * @param configuration the execution configuration, with the error configuration
     */
    MicroProfileExceptionResolver(GraphQLExecutionConfiguration configuration) {
        this.errors = configuration.getErrors();
    }

    @Override
    public @Nullable GraphQLError resolve(Throwable exception, GraphQLError error) {
        Throwable cause = StreamErrors.unwrap(exception);
        if (cause instanceof GraphQLError graphQLError) {
            // Micronaut GraphQL reports it with its classification and extensions, unless a future wraps it
            return cause == exception ? null : GraphqlErrorBuilder.newError()
                .message(graphQLError.getMessage())
                .errorType(graphQLError.getErrorType())
                .extensions(graphQLError.getExtensions())
                .path(error.getPath())
                .locations(error.getLocations())
                .build();
        }
        if ((cause instanceof RuntimeException || cause instanceof Error)
            && (cause == exception || !matches(cause.getClass(), errors.getShowMessagesFor()))) {
            return null;
        }
        String message = cause.getMessage();
        if (message == null || matches(cause.getClass(), errors.getHideMessagesFor())) {
            return null;
        }
        return GraphqlErrorBuilder.newError()
            .message(message)
            .errorType(ErrorType.DataFetchingException)
            .path(error.getPath())
            .locations(error.getLocations())
            .build();
    }

    @Override
    public int getOrder() {
        return LOWEST_PRECEDENCE;
    }

    private static boolean matches(Class<?> type, List<String> classNames) {
        if (classNames.isEmpty()) {
            return false;
        }
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            if (classNames.contains(current.getName()) || matches(current.getInterfaces(), classNames)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matches(Class<?>[] interfaces, List<String> classNames) {
        for (Class<?> type : interfaces) {
            if (classNames.contains(type.getName()) || matches(type.getInterfaces(), classNames)) {
                return true;
            }
        }
        return false;
    }
}
