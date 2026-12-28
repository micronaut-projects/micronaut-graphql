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

import graphql.ErrorClassification;
import graphql.ExceptionWhileDataFetching;
import graphql.ExecutionResult;
import graphql.GraphQLContext;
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
import graphql.schema.DataFetchingEnvironment;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.propagation.PropagatedContext;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;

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

    private final List<Handler> handlers;
    private final @Nullable GraphQLErrorMethods errorMethods;
    private final List<GraphQLExceptionResolver> exceptionResolvers;
    private final GraphQLExecutionConfiguration.ErrorsConfiguration errorsConfiguration;
    private final @Nullable Integer maxErrors;
    private final ConcurrentHashMap<Class<?>, List<Handler>> applicableCache = new ConcurrentHashMap<>();
    private volatile int cachedMethodCount = -1;

    GraphQLErrorMapper(List<Handler> handlers,
                       @Nullable GraphQLErrorMethods errorMethods,
                       List<GraphQLExceptionResolver> exceptionResolvers,
                       GraphQLExecutionConfiguration.ErrorsConfiguration errorsConfiguration,
                       @Nullable Integer maxErrors) {
        this.handlers = handlers;
        this.errorMethods = errorMethods;
        this.exceptionResolvers = exceptionResolvers;
        this.errorsConfiguration = errorsConfiguration;
        this.maxErrors = maxErrors;
    }

    static ExecutionResult notExecuted(GraphQLErrorType errorType, String message) {
        return ExecutionResult.newExecutionResult()
                .addError(GraphqlErrorBuilder.newError().message(message).errorType(errorType).build())
                .build();
    }

    /**
     * Builds an execution result for an operation that did not execute, adding
     * {@code extensions.code} when {@code graphql.execution.errors.code-extension} is enabled.
     *
     * @param errorType the classification of the error
     * @param message   the error message
     * @return the execution result
     */
    ExecutionResult notExecutedResult(GraphQLErrorType errorType, String message) {
        return withCodeExtension(notExecuted(errorType, message));
    }

    ExecutionResult failed(Throwable e) {
        if (e instanceof AbortExecutionException abort && abort.getUnderlyingErrors() != null && !abort.getUnderlyingErrors().isEmpty()) {
            return withCodeExtension(ExecutionResult.newExecutionResult()
                    .errors(limit(abort.getUnderlyingErrors(), 0).stream().map(this::normalize).toList())
                    .build());
        }
        if (e instanceof GraphQLError graphQLError) {
            return withCodeExtension(ExecutionResult.newExecutionResult().addError(normalize(graphQLError)).build());
        }
        if (e instanceof RuntimeException runtimeException) {
            throw runtimeException;
        }
        if (e instanceof Error error) {
            throw error;
        }
        throw new CompletionException(e);
    }

    @SuppressWarnings({"java:S2583", "java:S2589"}) // an error class of the application may have no message or type
    private GraphQLError normalize(GraphQLError error) {
        if (error.getMessage() != null && error.getErrorType() != null) {
            return error;
        }
        return GraphqlErrorBuilder.newError()
                .message(error.getMessage() != null ? error.getMessage() : errorsConfiguration.getDefaultMessage())
                .errorType(error.getErrorType() != null ? error.getErrorType() : graphql.ErrorType.DataFetchingException)
                .path(error.getPath())
                .locations(error.getLocations())
                .extensions(error.getExtensions())
                .build();
    }

    /**
     * @return whether a {@link io.micronaut.graphql.annotation.GraphQLError} method takes the environment of
     * the field that failed, which an execution must then record in its {@link FetchEnvironments}
     */
    boolean needsEnvironments() {
        return errorMethods != null && errorMethods.needsEnvironments();
    }

    /**
     * Makes a failure of the source of a subscription the last event of its stream, after the
     * events that the source gave before: a result without data, whose error
     * {@link #mapErrors(ExecutionResult, FetchEnvironments)} maps as it does that of any field, and
     * that each protocol sends as the error that ends the stream. A {@link VirtualMachineError}, and
     * a failure of GraphQL Java to execute an event, still fail the stream.
     *
     * @param result  the result of an execution
     * @param context the context of the execution
     * @return the result, or that of a subscription with such a stream
     */
    static ExecutionResult sourceFailuresAsEvents(ExecutionResult result, GraphQLContext context) {
        DataFetchingEnvironment field = context.get(OperationTypeInstrumentation.SUBSCRIPTION_FIELD_KEY);
        if (field == null || !result.isDataPresent() || !(result.getData() instanceof Publisher<?> events)) {
            return result;
        }
        FetchEnvironments environments = context.get(FetchEnvironments.KEY);
        // the source completes as it fails, with its failure in the context
        Flux<Object> mappable = ContextFlux.<Object>inCurrent(events).concatWith(Mono.defer(() -> {
            Throwable failure = context.get(OperationTypeInstrumentation.SOURCE_FAILURE_KEY);
            if (failure == null) {
                return Mono.empty();
            }
            GraphQLError error = new ExceptionWhileDataFetching(field.getExecutionStepInfo().getPath(), failure,
                    field.getField().getSourceLocation());
            if (environments != null) {
                environments.record(List.of(error), field);
            }
            return Mono.just(ExecutionResult.newExecutionResult().addError(error).build());
        }));
        return result.transform(builder -> builder.data(mappable));
    }

    ExecutionResult mapErrors(ExecutionResult executionResult) {
        return mapErrors(executionResult, null);
    }

    /**
     * Maps the errors of a result.
     *
     * @param executionResult the result
     * @param environments    the environments of the fields that failed, if they were recorded
     * @return the result with the errors mapped
     */
    ExecutionResult mapErrors(ExecutionResult executionResult, @Nullable FetchEnvironments environments) {
        ExecutionResult mapped = executionResult;
        List<GraphQLError> errors = executionResult.getErrors();
        if (!errors.isEmpty()) {
            List<GraphQLError> mappedErrors = mapErrorList(errors, environments);
            if (mappedErrors != null) {
                // an incremental result stays one, with its incremental payloads
                mapped = executionResult.transform(builder -> builder.errors(mappedErrors));
            }
        }
        if (mapped instanceof IncrementalExecutionResult incremental && incremental.getIncremental() != null) {
            List<IncrementalPayload> payloads = mapPayloads(incremental.getIncremental(), environments);
            if (payloads != null) {
                mapped = IncrementalExecutionResultImpl.fromIncrementalExecutionResult(incremental)
                        .incremental(payloads)
                        .build();
            }
        }
        mapped = withCodeExtension(mapped);
        if (mapped.isDataPresent() && mapped.getData() instanceof Publisher<?> events) {
            // a subscription: map the errors of each event, on whatever thread gives it, in the
            // context of the request, as whoever delivers the events subscribes to them and cancels
            // them on a thread of its own
            PropagatedContext context = PropagatedContext.getOrEmpty();
            Flux<ExecutionResult> mappedEvents = ContextFlux.inCurrent(events).map(event -> StreamErrors.signalled(context, () ->
                    event instanceof ExecutionResult eventResult ? mapErrors(eventResult, environments) : unexpectedEvent(event)))
                    // a handler may report no error for a failed source, which then just ends
                    .filter(event -> event.isDataPresent() || !event.getErrors().isEmpty());
            return mapped.transform(builder -> builder.data(mappedEvents));
        }
        return mapped;
    }

    /**
     * Maps the errors of the incremental payloads of a later result of an operation that defers
     * fragments.
     *
     * @param result       the later result
     * @param environments the environments of the fields that failed, if they were recorded
     * @return the result with the errors of its payloads mapped
     */
    DelayedIncrementalPartialResult mapErrors(DelayedIncrementalPartialResult result, @Nullable FetchEnvironments environments) {
        List<IncrementalPayload> payloads = result.getIncremental() == null ? null : mapPayloads(result.getIncremental(), environments);
        if (payloads == null) {
            return result;
        }
        return DelayedIncrementalPartialResultImpl.newIncrementalExecutionResult()
                .incrementalItems(payloads)
                .hasNext(result.hasNext())
                .extensions(result.getExtensions())
                .build();
    }

    /**
     * Resolves the data-fetching errors of a list of errors, and limits their number.
     *
     * @return the mapped errors, or {@code null} if they are unchanged
     */
    private @Nullable List<GraphQLError> mapErrorList(@Nullable List<GraphQLError> errors, @Nullable FetchEnvironments environments) {
        if (errors == null || errors.isEmpty()) {
            return null;
        }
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
                mappedErrors.addAll(resolve(StreamErrors.unwrap(fetchError.getException()), fetchError, environment(fetchError, environments)));
            } else if (mappedErrors != null) {
                mappedErrors.add(error);
            }
        }
        // the environments of the errors that are dropped are forgotten without being used: a
        // subscription, or the payloads of deferred fragments, record theirs in the same environments
        for (GraphQLError error : errors.subList(kept.size(), errors.size())) {
            environment(error, environments);
        }
        return mappedErrors == null ? null : limit(mappedErrors, dropped);
    }

    /**
     * @return the environment of the field that failed, which is forgotten, or {@code null} if none
     * was recorded
     */
    private static @Nullable DataFetchingEnvironment environment(GraphQLError error, @Nullable FetchEnvironments environments) {
        return environments == null ? null : environments.remove(error);
    }

    /**
     * @return the payloads with their errors mapped, or {@code null} if they are unchanged
     */
    private @Nullable List<IncrementalPayload> mapPayloads(List<IncrementalPayload> payloads, @Nullable FetchEnvironments environments) {
        List<IncrementalPayload> mappedPayloads = null;
        for (int i = 0; i < payloads.size(); i++) {
            IncrementalPayload payload = payloads.get(i);
            IncrementalPayload mapped = mapPayload(payload, environments);
            if (mapped != payload && mappedPayloads == null) {
                mappedPayloads = new ArrayList<>(payloads.subList(0, i));
            }
            if (mappedPayloads != null) {
                mappedPayloads.add(mapped);
            }
        }
        return mappedPayloads;
    }

    /**
     * @return a copy of the payload with its errors mapped, or the payload itself if they are unchanged
     */
    private IncrementalPayload mapPayload(IncrementalPayload payload, @Nullable FetchEnvironments environments) {
        List<GraphQLError> errors = payload.getErrors();
        if (errors == null || errors.isEmpty()) {
            return payload;
        }
        return switch (payload) {
            case DeferPayload deferred -> {
                List<GraphQLError> mapped = mapPayloadErrors(errors, environments);
                yield mapped == errors ? payload : DeferPayload.newDeferredItem().from(deferred).errors(mapped).build();
            }
            case StreamPayload streamed -> {
                List<GraphQLError> mapped = mapPayloadErrors(errors, environments);
                yield mapped == errors ? payload : StreamPayload.newStreamedItem().from(streamed).errors(mapped).build();
            }
            default -> payload;
        };
    }

    private List<GraphQLError> mapPayloadErrors(List<GraphQLError> errors, @Nullable FetchEnvironments environments) {
        List<GraphQLError> mapped = mapErrorList(errors, environments);
        return withCodeExtension(mapped == null ? errors : mapped);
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

    private List<GraphQLError> resolve(Throwable exception, GraphQLError error, @Nullable DataFetchingEnvironment environment) {
        List<GraphQLError> handled = handle(exception, error, environment);
        if (handled != null) {
            return handled;
        }
        for (GraphQLExceptionResolver resolver : exceptionResolvers) {
            GraphQLError resolved = resolver.resolve(exception, error);
            if (resolved != null) {
                return List.of(resolved);
            }
        }
        return List.of(report(exception, error));
    }

    /**
     * Asks the handlers of the types that the exception is an instance of, the most specific type
     * first, and handlers of the same type in {@link io.micronaut.core.order.Ordered} order.
     *
     * @return the errors of the first handler that handles the exception, or {@code null}
     */
    private @Nullable List<GraphQLError> handle(Throwable exception, GraphQLError error, @Nullable DataFetchingEnvironment environment) {
        List<Handler> methods = errorMethods == null ? List.of() : errorMethods.handlers();
        if (handlers.isEmpty() && methods.isEmpty()) {
            return null;
        }
        List<Handler> applicable = applicableHandlers(exception.getClass(), methods);
        for (Handler handler : applicable) {
            List<GraphQLError> handled = handler.handle(exception, error, environment);
            if (handled != null) {
                List<GraphQLError> located = new ArrayList<>(handled.size());
                for (GraphQLError graphQLError : handled) {
                    located.add(located(exception, graphQLError, error));
                }
                return located;
            }
        }
        return null;
    }

    private List<Handler> applicableHandlers(Class<?> exceptionType, List<Handler> methods) {
        int currentCount = methods.size();
        if (cachedMethodCount != currentCount) {
            applicableCache.clear();
            cachedMethodCount = currentCount;
        }
        return applicableCache.computeIfAbsent(exceptionType, type -> {
            List<Handler> matched = new ArrayList<>(2);
            addApplicable(handlers, type, matched);
            addApplicable(methods, type, matched);
            if (matched.size() > 1) {
                matched.sort(Comparator.<Handler>comparingInt(handler -> distance(type, handler.type()))
                        .thenComparingInt(Handler::order));
            }
            return List.copyOf(matched);
        });
    }

    private static void addApplicable(List<Handler> handlers, Class<?> exceptionType, List<Handler> applicable) {
        for (Handler handler : handlers) {
            if (handler.type().isAssignableFrom(exceptionType)) {
                applicable.add(handler);
            }
        }
    }

    /**
     * @return the number of steps, through superclasses and interfaces, from a type to one of its
     * supertypes
     */
    static int distance(Class<?> type, Class<?> supertype) {
        if (type == supertype) {
            return 0;
        }
        Set<Class<?>> visited = new HashSet<>();
        visited.add(type);
        List<Class<?>> level = List.of(type);
        for (int depth = 0; !level.isEmpty(); depth++) {
            List<Class<?>> next = new ArrayList<>();
            for (Class<?> current : level) {
                if (current == supertype) {
                    return depth;
                }
                addSupertypes(current, visited, next);
            }
            level = next;
        }
        return Integer.MAX_VALUE;
    }

    private static void addSupertypes(Class<?> type, Set<Class<?>> visited, List<Class<?>> supertypes) {
        Class<?> superclass = type.getSuperclass();
        if (superclass != null && visited.add(superclass)) {
            supertypes.add(superclass);
        }
        for (Class<?> iface : type.getInterfaces()) {
            if (visited.add(iface)) {
                supertypes.add(iface);
            }
        }
    }

    /**
     * @return the error, or, if it lacks a path, locations, a message or a type, a copy of it with
     * the path or the locations of the error GraphQL Java made of the exception, each filled in
     * independently, and with a message and a type
     */
    @SuppressWarnings({"java:S2583", "java:S2589"}) // an error class of the application may have no message or type
    private GraphQLError located(Throwable exception, GraphQLError handled, GraphQLError error) {
        boolean hasPath = handled.getPath() != null;
        boolean hasLocations = handled.getLocations() != null && !handled.getLocations().isEmpty();
        if (hasPath && hasLocations && handled.getMessage() != null && handled.getErrorType() != null) {
            return handled;
        }
        return complete(exception, handled, error)
                .path(hasPath ? handled.getPath() : error.getPath())
                .locations(hasLocations ? handled.getLocations() : error.getLocations())
                .build();
    }

    /**
     * Copies an error of the application, which may lack the message and the type that every error
     * has. The exception of an error without a message is logged, as nothing else tells its cause,
     * and the error has the id that it was logged with.
     *
     * @param exception the exception that the error is reported for
     * @param own       the error of the application
     * @param error     the error GraphQL Java made of the exception
     * @return a copy of the application's error, without its path and locations
     */
    @SuppressWarnings({"java:S2583", "java:S2589"}) // an error class of the application may have no message or type
    private GraphqlErrorBuilder<?> complete(Throwable exception, GraphQLError own, GraphQLError error) {
        String message = own.getMessage();
        ErrorClassification errorType = own.getErrorType();
        Map<String, Object> extensions = own.getExtensions();
        if (message == null) {
            message = errorsConfiguration.getDefaultMessage();
            extensions = extensions == null ? new LinkedHashMap<>(2) : new LinkedHashMap<>(extensions);
            extensions.put(ERROR_ID, log(exception, error));
        }
        return GraphqlErrorBuilder.newError()
                .message(message)
                .errorType(errorType != null ? errorType : graphql.ErrorType.DataFetchingException)
                .extensions(extensions);
    }

    /**
     * @return the id that the exception was logged with, which lets the error that a client reports
     * be found in the log
     */
    private static String log(Throwable exception, GraphQLError error) {
        String errorId = UUID.randomUUID().toString();
        LOG.error("Exception while fetching data ({}) [errorId={}]: {}", error.getPath(), errorId, exception.getMessage(), exception);
        return errorId;
    }

    private GraphQLError report(Throwable exception, GraphQLError error) {
        if (exception instanceof GraphQLError graphQLError) {
            return complete(exception, graphQLError, error)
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
        return GraphqlErrorBuilder.newError()
                .message(errorsConfiguration.getDefaultMessage())
                .errorType(GraphQLErrorType.INTERNAL_ERROR)
                .path(error.getPath())
                .locations(error.getLocations())
                .extensions(Map.of(ERROR_ID, log(exception, error)))
                .build();
    }

    /**
     * Adds {@code extensions.code} to the errors of a result that have none, when
     * {@code graphql.execution.errors.code-extension} is enabled.
     *
     * @param result the result
     * @return the result, whose errors have a code
     */
    ExecutionResult withCodeExtension(ExecutionResult result) {
        if (!errorsConfiguration.isCodeExtension()) {
            return result;
        }
        List<GraphQLError> errors = result.getErrors();
        List<GraphQLError> updated = withCodeExtension(errors);
        if (updated == errors) {
            return result;
        }
        return result.transform(builder -> builder.errors(updated));
    }

    private @Nullable List<GraphQLError> withCodeExtension(@Nullable List<GraphQLError> errors) {
        if (!errorsConfiguration.isCodeExtension() || errors == null || errors.isEmpty()) {
            return errors;
        }
        List<GraphQLError> updated = null;
        for (int i = 0; i < errors.size(); i++) {
            GraphQLError error = errors.get(i);
            GraphQLError aliased = withCodeExtension(error);
            if (aliased != error) {
                if (updated == null) {
                    updated = new ArrayList<>(errors.subList(0, i));
                }
                updated.add(aliased);
            } else if (updated != null) {
                updated.add(error);
            }
        }
        return updated == null ? errors : updated;
    }

    private static GraphQLError withCodeExtension(GraphQLError error) {
        if (error.getErrorType() == null || error.getMessage() == null) {
            // no classification to mirror, or no message, which the builder requires
            return error;
        }
        Map<String, Object> existing = error.getExtensions();
        if (existing != null && existing.containsKey("code")) {
            return error;
        }
        Map<String, Object> extensions = existing == null ? new LinkedHashMap<>(2) : new LinkedHashMap<>(existing);
        extensions.put("code", error.getErrorType().toString());
        return GraphqlErrorBuilder.newError()
                .message(error.getMessage())
                .errorType(error.getErrorType())
                .locations(error.getLocations())
                .path(error.getPath())
                .extensions(extensions)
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

    /**
     * Turns an exception of a type into errors: a {@link GraphQLExceptionHandler} bean, or a
     * {@link io.micronaut.graphql.annotation.GraphQLError} method.
     */
    interface Handler {

        /**
         * @return the type of exception that the handler handles
         */
        Class<?> type();

        /**
         * @return the order of the handler among those of the same type
         */
        default int order() {
            return 0;
        }

        /**
         * @param exception   the exception, an instance of {@link #type()}
         * @param error       the error GraphQL Java made of it
         * @param environment the environment of the field that failed, if it was recorded
         * @return the errors to report, or {@code null} to leave the exception to the next handler
         */
        @Nullable List<GraphQLError> handle(Throwable exception, GraphQLError error, @Nullable DataFetchingEnvironment environment);
    }

    /**
     * A {@link GraphQLExceptionHandler} bean, of the type that its bean definition resolved.
     *
     * @param type    the type of exception that it handles
     * @param handler the handler
     */
    record ExceptionHandler(Class<?> type, GraphQLExceptionHandler<Throwable> handler) implements Handler {

        @Override
        public int order() {
            return handler.getOrder();
        }

        @Override
        public @Nullable List<GraphQLError> handle(Throwable exception, GraphQLError error, @Nullable DataFetchingEnvironment environment) {
            GraphQLError handled = handler.handle(exception, error);
            return handled == null ? null : List.of(handled);
        }
    }
}
