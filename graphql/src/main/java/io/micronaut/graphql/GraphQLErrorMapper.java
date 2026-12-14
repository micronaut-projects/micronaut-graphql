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

import graphql.ExceptionWhileDataFetching;
import graphql.ExecutionResult;
import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import graphql.execution.AbortExecutionException;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionException;

/**
 * Maps data-fetching exceptions and execution failures into GraphQL errors according to
 * {@link GraphQLExceptionResolver} beans and {@link GraphQLExecutionConfiguration.ErrorsConfiguration}.
 *
 * @since 6.0.0
 */
@Internal
final class GraphQLErrorMapper {

    /**
     * The extension of a masked error that holds the id that the exception was logged with.
     */
    static final String ERROR_ID = "errorId";

    private static final Logger LOG = LoggerFactory.getLogger(GraphQLErrorMapper.class);

    private final List<GraphQLExceptionResolver> exceptionResolvers;
    private final GraphQLExecutionConfiguration.ErrorsConfiguration errorsConfiguration;
    private final @Nullable Integer maxErrors;

    GraphQLErrorMapper(List<GraphQLExceptionResolver> exceptionResolvers,
                       GraphQLExecutionConfiguration.ErrorsConfiguration errorsConfiguration,
                       @Nullable Integer maxErrors) {
        this.exceptionResolvers = exceptionResolvers;
        this.errorsConfiguration = errorsConfiguration;
        this.maxErrors = maxErrors;
    }

    static ExecutionResult notExecuted(GraphQLErrorType errorType, String message) {
        return ExecutionResult.newExecutionResult()
                .addError(GraphqlErrorBuilder.newError().message(message).errorType(errorType).build())
                .build();
    }

    static Throwable unwrap(Throwable e) {
        Throwable cause = e;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    ExecutionResult failed(Throwable e) {
        if (e instanceof AbortExecutionException abort && abort.getUnderlyingErrors() != null && !abort.getUnderlyingErrors().isEmpty()) {
            return ExecutionResult.newExecutionResult().errors(limit(abort.getUnderlyingErrors(), 0)).build();
        }
        if (e instanceof GraphQLError graphQLError) {
            return ExecutionResult.newExecutionResult().addError(graphQLError).build();
        }
        if (e instanceof RuntimeException runtimeException) {
            throw runtimeException;
        }
        if (e instanceof Error error) {
            throw error;
        }
        throw new CompletionException(e);
    }

    ExecutionResult mapErrors(ExecutionResult executionResult) {
        ExecutionResult mapped = executionResult;
        List<GraphQLError> errors = executionResult.getErrors();
        if (!errors.isEmpty()) {
            // the errors beyond the limit are dropped before they are resolved or logged
            int dropped = maxErrors != null && errors.size() > maxErrors ? errors.size() - maxErrors : 0;
            List<GraphQLError> kept = dropped > 0 ? errors.subList(0, maxErrors) : errors;
            List<GraphQLError> mappedErrors = dropped > 0 ? new ArrayList<>(kept.size() + 1) : null;
            for (int i = 0; i < kept.size(); i++) {
                GraphQLError error = kept.get(i);
                if (error instanceof ExceptionWhileDataFetching fetchError) {
                    if (mappedErrors == null) {
                        mappedErrors = new ArrayList<>(errors.subList(0, i));
                    }
                    mappedErrors.add(resolve(fetchError.getException(), fetchError));
                } else if (mappedErrors != null) {
                    mappedErrors.add(error);
                }
            }
            if (mappedErrors != null) {
                List<GraphQLError> finalErrors = limit(mappedErrors, dropped);
                mapped = executionResult.transform(builder -> builder.errors(finalErrors));
            }
        }
        if (mapped.isDataPresent() && mapped.getData() instanceof Publisher<?> events) {
            // a subscription: map the errors of each event
            Flux<ExecutionResult> mappedEvents = Flux.from(events).map(event ->
                    event instanceof ExecutionResult eventResult ? mapErrors(eventResult) : unexpectedEvent(event));
            return mapped.transform(builder -> builder.data(mappedEvents));
        }
        return mapped;
    }

    /**
     * Keeps the errors up to the limit, and replaces the rest, and those already dropped, with one
     * error that says how many were dropped.
     */
    private List<GraphQLError> limit(List<GraphQLError> errors, int alreadyDropped) {
        int dropped = alreadyDropped;
        List<GraphQLError> kept = errors;
        if (maxErrors != null && errors.size() > maxErrors) {
            dropped += errors.size() - maxErrors;
            kept = errors.subList(0, maxErrors);
        }
        if (dropped == 0) {
            return errors;
        }
        List<GraphQLError> limited = new ArrayList<>(kept.size() + 1);
        limited.addAll(kept);
        limited.add(GraphqlErrorBuilder.newError()
                .message(dropped + " more errors were dropped: a result reports at most " + maxErrors)
                .errorType(GraphQLErrorType.TOO_MANY_ERRORS)
                .extensions(Map.of("droppedErrors", dropped))
                .build());
        return limited;
    }

    private static ExecutionResult unexpectedEvent(Object event) {
        throw new IllegalArgumentException("Subscription data is an invalid type " + event.getClass().getName() + " - expected to be an ExecutionResult");
    }

    private GraphQLError resolve(Throwable exception, GraphQLError error) {
        for (GraphQLExceptionResolver resolver : exceptionResolvers) {
            GraphQLError resolved = resolver.resolve(exception, error);
            if (resolved != null) {
                return resolved;
            }
        }
        if (exception instanceof GraphQLError graphQLError) {
            return GraphqlErrorBuilder.newError()
                    .message(graphQLError.getMessage())
                    .errorType(graphQLError.getErrorType())
                    .extensions(graphQLError.getExtensions())
                    .path(error.getPath())
                    .locations(error.getLocations())
                    .build();
        }
        String message = exception.getMessage();
        if (message != null
                && matches(exception.getClass(), errorsConfiguration.getShowMessagesFor())
                && !matches(exception.getClass(), errorsConfiguration.getHideMessagesFor())) {
            return GraphqlErrorBuilder.newError()
                    .message(message)
                    .errorType(graphql.ErrorType.DataFetchingException)
                    .path(error.getPath())
                    .locations(error.getLocations())
                    .build();
        }
        // the id, logged with the exception and reported with the masked error, lets the error a
        // client reports be found in the log
        String errorId = UUID.randomUUID().toString();
        LOG.error("Exception while fetching data ({}) [errorId={}]: {}", error.getPath(), errorId, message, exception);
        return GraphqlErrorBuilder.newError()
                .message(errorsConfiguration.getDefaultMessage())
                .errorType(GraphQLErrorType.INTERNAL_ERROR)
                .path(error.getPath())
                .locations(error.getLocations())
                .extensions(Map.of(ERROR_ID, errorId))
                .build();
    }

    private static boolean matches(@Nullable Class<?> type, List<String> classNames) {
        if (classNames.isEmpty() || type == null) {
            return false;
        }
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            if (classNames.contains(current.getName()) || matchesInterfaces(current.getInterfaces(), classNames)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesInterfaces(Class<?>[] interfaces, List<String> classNames) {
        for (Class<?> iface : interfaces) {
            if (classNames.contains(iface.getName()) || matchesInterfaces(iface.getInterfaces(), classNames)) {
                return true;
            }
        }
        return false;
    }
}
