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
import graphql.incremental.DeferPayload;
import graphql.incremental.DelayedIncrementalPartialResult;
import graphql.incremental.DelayedIncrementalPartialResultImpl;
import graphql.incremental.IncrementalExecutionResult;
import graphql.incremental.IncrementalExecutionResultImpl;
import graphql.incremental.IncrementalPayload;
import graphql.incremental.StreamPayload;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;

/**
 * Maps data-fetching exceptions and execution failures into GraphQL errors according to
 * {@link GraphQLExceptionResolver} beans and {@link GraphQLExecutionConfiguration.ErrorsConfiguration}.
 *
 * @since 6.0.0
 */
@Internal
final class GraphQLErrorMapper {

    private static final Logger LOG = LoggerFactory.getLogger(GraphQLErrorMapper.class);

    private final List<GraphQLExceptionResolver> exceptionResolvers;
    private final GraphQLExecutionConfiguration.ErrorsConfiguration errorsConfiguration;

    GraphQLErrorMapper(List<GraphQLExceptionResolver> exceptionResolvers,
                       GraphQLExecutionConfiguration.ErrorsConfiguration errorsConfiguration) {
        this.exceptionResolvers = exceptionResolvers;
        this.errorsConfiguration = errorsConfiguration;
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
            return ExecutionResult.newExecutionResult().errors(abort.getUnderlyingErrors()).build();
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
            List<GraphQLError> mappedErrors = mapErrorList(errors);
            if (mappedErrors != null) {
                // an incremental result stays one, with its incremental payloads
                mapped = executionResult.transform(builder -> builder.errors(mappedErrors));
            }
        }
        if (mapped instanceof IncrementalExecutionResult incremental && incremental.getIncremental() != null) {
            List<IncrementalPayload> payloads = mapPayloads(incremental.getIncremental());
            if (payloads != null) {
                mapped = IncrementalExecutionResultImpl.fromIncrementalExecutionResult(incremental)
                        .incremental(payloads)
                        .build();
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

    DelayedIncrementalPartialResult mapErrors(DelayedIncrementalPartialResult result) {
        List<IncrementalPayload> payloads = result.getIncremental() == null ? null : mapPayloads(result.getIncremental());
        if (payloads == null) {
            return result;
        }
        return DelayedIncrementalPartialResultImpl.newIncrementalExecutionResult()
                .incrementalItems(payloads)
                .hasNext(result.hasNext())
                .extensions(result.getExtensions())
                .build();
    }

    private @Nullable List<GraphQLError> mapErrorList(@Nullable List<GraphQLError> errors) {
        if (errors == null || errors.isEmpty()) {
            return null;
        }
        List<GraphQLError> mappedErrors = null;
        for (int i = 0; i < errors.size(); i++) {
            GraphQLError error = errors.get(i);
            if (error instanceof ExceptionWhileDataFetching fetchError) {
                if (mappedErrors == null) {
                    mappedErrors = new ArrayList<>(errors.subList(0, i));
                }
                mappedErrors.add(resolve(fetchError.getException(), fetchError));
            } else if (mappedErrors != null) {
                mappedErrors.add(error);
            }
        }
        return mappedErrors;
    }

    private @Nullable List<IncrementalPayload> mapPayloads(List<IncrementalPayload> payloads) {
        List<IncrementalPayload> mappedPayloads = null;
        for (int i = 0; i < payloads.size(); i++) {
            IncrementalPayload payload = payloads.get(i);
            List<GraphQLError> errors = payload instanceof DeferPayload || payload instanceof StreamPayload
                    ? mapErrorList(payload.getErrors())
                    : null;
            if (errors != null && mappedPayloads == null) {
                mappedPayloads = new ArrayList<>(payloads.subList(0, i));
            }
            if (mappedPayloads != null) {
                if (errors == null) {
                    mappedPayloads.add(payload);
                } else if (payload instanceof DeferPayload deferPayload) {
                    mappedPayloads.add(DeferPayload.newDeferredItem().from(deferPayload).errors(errors).build());
                } else if (payload instanceof StreamPayload streamPayload) {
                    mappedPayloads.add(StreamPayload.newStreamedItem().from(streamPayload).errors(errors).build());
                } else {
                    mappedPayloads.add(payload);
                }
            }
        }
        return mappedPayloads;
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
        LOG.error("Exception while fetching data ({}): {}", error.getPath(), message, exception);
        return GraphqlErrorBuilder.newError()
                .message(errorsConfiguration.getDefaultMessage())
                .errorType(GraphQLErrorType.INTERNAL_ERROR)
                .path(error.getPath())
                .locations(error.getLocations())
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
