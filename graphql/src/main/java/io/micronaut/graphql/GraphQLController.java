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

import graphql.ExecutionResult;
import graphql.language.OperationDefinition;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.HttpRequestWrapper;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.ServerHttpRequest;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.http.multipart.CompletedPart;
import io.micronaut.http.server.multipart.MultipartBody;
import io.micronaut.scheduling.TaskExecutors;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import org.jspecify.annotations.Nullable;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

import static io.micronaut.graphql.GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON;
import static io.micronaut.http.HttpStatus.BAD_REQUEST;
import static io.micronaut.http.HttpStatus.UNPROCESSABLE_ENTITY;
import static io.micronaut.http.HttpStatus.UNSUPPORTED_MEDIA_TYPE;
import static io.micronaut.http.MediaType.ALL;
import static io.micronaut.http.MediaType.APPLICATION_GRAPHQL_TYPE;
import static io.micronaut.http.MediaType.APPLICATION_JSON;
import static io.micronaut.http.MediaType.APPLICATION_JSON_TYPE;
import static io.micronaut.http.MediaType.MULTIPART_FORM_DATA;

/**
 * The GraphQL endpoint, following the
 * <a href="https://graphql.github.io/graphql-over-http/draft/">GraphQL over HTTP</a> specification.
 * It answers with {@code application/graphql-response+json}, or {@code application/json} when the
 * client prefers it, and reports a request that fails before execution with a 4xx status and a
 * GraphQL-shaped error.
 *
 * @author Marcel Overdijk
 * @author James Kleeh
 * @author Alexey Zhokhov
 * @author Graeme Rocher
 * @since 1.0
 */
@Controller("${" + GraphQLConfiguration.PATH_CONFIG + ":" + GraphQLConfiguration.DEFAULT_PATH + "}")
public class GraphQLController {

    private static final Set<OperationDefinition.Operation> GET_OPERATIONS = EnumSet.of(OperationDefinition.Operation.QUERY);
    private static final Set<OperationDefinition.Operation> POST_OPERATIONS = EnumSet.of(
            OperationDefinition.Operation.QUERY, OperationDefinition.Operation.MUTATION);
    private static final String QUERY = "query";
    private static final String OPERATION_NAME = "operationName";
    private static final String VARIABLES = "variables";
    private static final String EXTENSIONS = "extensions";

    private final GraphQLExecutor executor;
    private final GraphQLJsonSerializer graphQLJsonSerializer;
    private final GraphQLHttpConfiguration httpConfiguration;
    private final GraphQLHttpStatusMapper statusMapper;
    private final ExecutorService blockingExecutor;

    /**
     * Default constructor.
     *
     * @param executor               the {@link GraphQLExecutor} instance
     * @param graphQLJsonSerializer  the {@link GraphQLJsonSerializer} instance
     * @param httpConfiguration      the {@link GraphQLHttpConfiguration} instance
     * @param executionConfiguration the {@link GraphQLExecutionConfiguration} instance
     * @param blockingExecutor       the blocking executor for multipart body processing and execution
     * @since 6.0.0
     */
    @Inject
    public GraphQLController(
            GraphQLExecutor executor,
            GraphQLJsonSerializer graphQLJsonSerializer,
            GraphQLHttpConfiguration httpConfiguration,
            GraphQLExecutionConfiguration executionConfiguration,
            @Named(TaskExecutors.BLOCKING) ExecutorService blockingExecutor) {
        this.executor = executor;
        this.graphQLJsonSerializer = graphQLJsonSerializer;
        this.httpConfiguration = httpConfiguration;
        this.statusMapper = new GraphQLHttpStatusMapper(graphQLJsonSerializer, httpConfiguration, executionConfiguration);
        this.blockingExecutor = blockingExecutor;
    }

    /**
     * Handles GraphQL {@code GET} requests. A {@code GET} request may only execute a query: a
     * {@code GET} must be safe, and browsers send it cross-origin, with cookies, without a CORS
     * preflight. Any other operation is answered with {@code 405}.
     *
     * @param query         the GraphQL document
     * @param operationName the name of the operation to execute
     * @param variables     the JSON-encoded variables
     * @param extensions    the JSON-encoded extensions
     * @param httpRequest   the HTTP request
     * @return the GraphQL response
     */
    @Get(produces = {APPLICATION_GRAPHQL_RESPONSE_JSON, APPLICATION_JSON, ALL})
    public CompletionStage<MutableHttpResponse<byte[]>> get(
            @Nullable @QueryValue(QUERY) String query,
            @Nullable @QueryValue(OPERATION_NAME) String operationName,
            @Nullable @QueryValue(VARIABLES) String variables,
            @Nullable @QueryValue(EXTENSIONS) String extensions,
            HttpRequest<?> httpRequest) {
        try {
            MediaType responseType = GraphQLMediaTypeNegotiator.negotiate(httpRequest, httpConfiguration.isLegacyStatusCodes());
            if (responseType == null) {
                return CompletableFuture.completedFuture(statusMapper.notAcceptable());
            }
            if (query == null) {
                throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "The query parameter is required");
            }
            MutableHttpResponse<byte[]> httpResponse = HttpResponse.ok();
            GraphQLRequest request = graphQLRequest(query, emptyToNull(operationName),
                    decodeParameter(VARIABLES, variables), decodeParameter(EXTENSIONS, extensions),
                    GET_OPERATIONS, httpRequest, httpResponse);
            return execute(request, httpResponse, responseType);
        } catch (GraphQLRequestException e) {
            return CompletableFuture.completedFuture(statusMapper.requestError(e.getStatus(), e.getMessage()));
        }
    }

    /**
     * Handles GraphQL {@code POST} requests with an {@code application/json} body, or with an
     * {@code application/graphql} body holding the document.
     *
     * @param query         the GraphQL document, for an {@code application/graphql} request
     * @param operationName the name of the operation to execute, for an {@code application/graphql} request
     * @param variables     the JSON-encoded variables, for an {@code application/graphql} request
     * @param extensions    the JSON-encoded extensions, for an {@code application/graphql} request
     * @param httpRequest   the HTTP request
     * @return the GraphQL response
     */
    @Post(consumes = ALL, produces = {APPLICATION_GRAPHQL_RESPONSE_JSON, APPLICATION_JSON, ALL})
    public CompletionStage<MutableHttpResponse<byte[]>> post(
            @Nullable @QueryValue(QUERY) String query,
            @Nullable @QueryValue(OPERATION_NAME) String operationName,
            @Nullable @QueryValue(VARIABLES) String variables,
            @Nullable @QueryValue(EXTENSIONS) String extensions,
            HttpRequest<?> httpRequest) {
        MediaType responseType;
        try {
            responseType = GraphQLMediaTypeNegotiator.negotiate(httpRequest, httpConfiguration.isLegacyStatusCodes());
        } catch (GraphQLRequestException e) {
            return CompletableFuture.completedFuture(statusMapper.requestError(e.getStatus(), e.getMessage()));
        }
        if (responseType == null) {
            return CompletableFuture.completedFuture(statusMapper.notAcceptable());
        }
        MediaType contentType = httpRequest.getContentType().orElse(null);
        boolean json = APPLICATION_JSON_TYPE.equals(contentType);
        // Any other request needs the "application/graphql" Content-Type. Without it, the
        // request could be one that a browser sends cross-origin, with cookies, without a CORS
        // preflight: a form post, a text/plain body, or a POST with no body at all.
        if (!json && !(httpConfiguration.isLegacyContentTypes() && APPLICATION_GRAPHQL_TYPE.equals(contentType))) {
            return CompletableFuture.completedFuture(unsupportedContentType());
        }
        // cancelling the response cancels the reading of the body, or the execution once it has started
        return composeCancellable(readBody(httpRequest), body -> {
            try {
                if (json) {
                    return executeJson(body, httpRequest, responseType);
                }
                MutableHttpResponse<byte[]> httpResponse = HttpResponse.ok();
                String document = query != null ? query : new String(body, bodyCharset(httpRequest));
                if (query == null && document.isBlank()) {
                    throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "The GraphQL request body is required", true);
                }
                GraphQLRequest request = graphQLRequest(document, emptyToNull(operationName),
                        decodeParameter(VARIABLES, variables), decodeParameter(EXTENSIONS, extensions),
                        POST_OPERATIONS, httpRequest, httpResponse);
                return execute(request, httpResponse, responseType);
            } catch (GraphQLRequestException e) {
                return CompletableFuture.completedFuture(statusMapper.requestError(e, responseType));
            }
        }, null);
    }

    private MutableHttpResponse<byte[]> unsupportedContentType() {
        return statusMapper.requestError(UNSUPPORTED_MEDIA_TYPE, httpConfiguration.isLegacyContentTypes()
                ? "GraphQL POST requests must use the " + APPLICATION_JSON + " or " + MediaType.APPLICATION_GRAPHQL + " content type"
                : "GraphQL POST requests must use the " + APPLICATION_JSON + " content type");
    }

    private CompletionStage<byte[]> readBody(HttpRequest<?> httpRequest) {
        // a filter may continue with a wrapper of the request received, which is not a server
        // request itself: unless it sets a body, the bytes received are still the body
        ServerHttpRequest<?> serverRequest = setsBody(httpRequest) ? null : serverRequest(httpRequest);
        if (serverRequest != null) {
            return readReceivedBody(serverRequest);
        }
        // the body that a filter set, which replaces the bytes received, or the body of a request
        // that is not a server request
        Object body = httpRequest.getBody().orElse(null);
        try {
            if (body instanceof byte[] data) {
                return CompletableFuture.completedFuture(data);
            }
            if (body instanceof CharSequence text) {
                return CompletableFuture.completedFuture(text.toString().getBytes(bodyCharset(httpRequest)));
            }
            if (body != null) {
                // e.g. a Map: the JSON request it stands for
                return CompletableFuture.completedFuture(graphQLJsonSerializer.serializeToBytes(body));
            }
            return CompletableFuture.completedFuture(httpRequest.getBody(byte[].class).orElse(new byte[0]));
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /**
     * Reads the body from the buffer it arrived in, without converting it to a String.
     */
    private static CompletionStage<byte[]> readReceivedBody(ServerHttpRequest<?> serverRequest) {
        CompletableFuture<byte[]> bytes = new CompletableFuture<>();
        serverRequest.byteBody().buffer().whenComplete((body, e) -> {
            if (e != null) {
                bytes.completeExceptionally(e);
            } else if (bytes.isDone()) {
                // the response was cancelled while the body was buffered: release it unread
                body.close();
            } else {
                byte[] data;
                try {
                    data = body.toByteArray();
                } catch (Throwable ex) {
                    try {
                        body.close();
                    } catch (Throwable closeEx) {
                        ex.addSuppressed(closeEx);
                    }
                    bytes.completeExceptionally(ex);
                    return;
                }
                bytes.complete(data);
            }
        });
        return bytes;
    }

    /**
     * @return the charset of the body of a request, which its {@code Content-Type} names, or UTF-8,
     * which JSON always has. {@link HttpRequest#getCharacterEncoding()} falls back to the
     * {@code Accept-Charset} header, which is about the response
     */
    private static Charset bodyCharset(HttpRequest<?> httpRequest) {
        MediaType contentType = httpRequest.getContentType().orElse(null);
        if (contentType == null || APPLICATION_JSON_TYPE.equals(contentType)) {
            return StandardCharsets.UTF_8;
        }
        try {
            return contentType.getCharset().orElse(StandardCharsets.UTF_8);
        } catch (IllegalArgumentException _) {
            // the name of no charset that is known here
            return StandardCharsets.UTF_8;
        }
    }

    /**
     * Whether the request is one that a filter continued with, a mutable view or a wrapper of the
     * request received, that has a body: the body it set, as the body binding of Micronaut uses it,
     * and not the bytes received, which a mutable view of the request still gives.
     */
    private static boolean setsBody(HttpRequest<?> httpRequest) {
        return (httpRequest instanceof MutableHttpRequest<?> || httpRequest instanceof HttpRequestWrapper<?>)
                && httpRequest.getBody().isPresent();
    }

    /**
     * @return the server request that the request is, or wraps, e.g. as a request that a filter
     * continued with, or {@code null} if it is none
     */
    private static @Nullable ServerHttpRequest<?> serverRequest(HttpRequest<?> httpRequest) {
        HttpRequest<?> current = httpRequest;
        while (true) {
            if (current instanceof ServerHttpRequest<?> serverRequest) {
                return serverRequest;
            }
            if (!(current instanceof HttpRequestWrapper<?> wrapper)) {
                return null;
            }
            current = wrapper.getDelegate();
        }
    }

    /**
     * Handles GraphQL {@code POST} multipart requests, following the
     * <a href="https://github.com/jaydenseric/graphql-multipart-request-spec">GraphQL multipart request specification</a>.
     *
     * @param body        the multipart request body
     * @param httpRequest the HTTP request
     * @return the GraphQL response
     */
    @Post(consumes = MULTIPART_FORM_DATA, produces = {APPLICATION_GRAPHQL_RESPONSE_JSON, APPLICATION_JSON, ALL})
    public CompletionStage<MutableHttpResponse<byte[]>> postMultipart(@Body MultipartBody body, HttpRequest<?> httpRequest) {
        MediaType responseType;
        try {
            responseType = GraphQLMediaTypeNegotiator.negotiate(httpRequest, httpConfiguration.isLegacyStatusCodes());
            if (responseType == null) {
                return CompletableFuture.completedFuture(statusMapper.notAcceptable());
            }
            GraphQLMultipartParser.checkMultipartAccepted(httpRequest, httpConfiguration.getMultipart());
        } catch (GraphQLRequestException e) {
            return CompletableFuture.completedFuture(statusMapper.requestError(e.getStatus(), e.getMessage()));
        }
        // cancelling the response cancels the collection of the parts, an operation that has not
        // started on the blocking executor yet, or the execution once it has started
        CompletableFuture<MutableHttpResponse<byte[]>> execution = composeCancellable(
                GraphQLMultipartParser.collectParts(body, httpConfiguration.getMultipart().getMaxParts(), blockingExecutor), parts -> {
            try {
                return executeMultipartRequest(parts, httpRequest, responseType);
            } catch (GraphQLRequestException e) {
                return CompletableFuture.completedFuture(statusMapper.requestError(e, responseType));
            }
        }, blockingExecutor);
        CompletableFuture<MutableHttpResponse<byte[]>> response = handleInContext(execution,
                (r, e) -> e == null ? r : statusMapper.failed(HttpResponse.ok(), e));
        propagateCancellation(response, execution);
        return response;
    }

    /**
     * Composes a stage with the stage a function returns from its value, as
     * {@link CompletionStage#thenCompose} does, but so that cancelling the result cancels the stage that
     * is active: the first, or else the one the function returned. A result cancelled before the first
     * stage completes, or before the function runs on the executor, never runs the function.
     *
     * <p>The function runs in the context that is current now, that of the request, whatever thread
     * runs it: the executor, or the one that completes the first stage, such as the event loop that
     * reads the end of a body that arrives after its headers.</p>
     */
    private static <T, U> CompletableFuture<U> composeCancellable(CompletionStage<T> first,
                                                                Function<T, CompletionStage<U>> then,
                                                                @Nullable Executor executor) {
        if (executor == null && first instanceof CompletableFuture<T> ready && ready.state() == Future.State.SUCCESS) {
            // e.g. a body that arrived with its headers: the function runs now, in this context,
            // and its stage is the only one to cancel
            try {
                return then.apply(ready.resultNow()).toCompletableFuture();
            } catch (Throwable e) {
                return CompletableFuture.failedFuture(e);
            }
        }
        PropagatedContext context = PropagatedContext.getOrEmpty();
        CompletableFuture<U> result = new CompletableFuture<>();
        AtomicReference<CompletionStage<?>> active = new AtomicReference<>(first);
        BiConsumer<T, @Nullable Throwable> next = (value, error) -> {
            if (error != null) {
                result.completeExceptionally(error);
            } else if (!result.isDone()) {
                // otherwise cancelled before the function ran
                completeWith(result, active, () -> context.propagate(() -> then.apply(value)));
            }
        };
        if (executor == null) {
            first.whenComplete(next);
        } else {
            // an executor that rejects the task fails the stage it returns, and never runs it
            first.whenCompleteAsync(next, executor).whenComplete((r, e) -> {
                if (e != null && !result.isDone()) {
                    result.completeExceptionally(e);
                }
            });
        }
        propagateCancellation(result, active);
        return result;
    }

    /**
     * Completes a result with the stage a function returns, which becomes the active one.
     */
    private static <U> void completeWith(CompletableFuture<U> result, AtomicReference<CompletionStage<?>> active,
                                         Supplier<CompletionStage<U>> function) {
        CompletionStage<U> stage;
        try {
            stage = function.get();
        } catch (Throwable e) {
            result.completeExceptionally(e);
            return;
        }
        active.set(stage);
        if (result.isCancelled()) {
            // cancelled while the function ran, before the stage was active
            cancelQuietly(stage);
            return;
        }
        stage.whenComplete((value, error) -> {
            if (error != null) {
                result.completeExceptionally(error);
            } else {
                result.complete(value);
            }
        });
    }

    /**
     * Handles the outcome of a stage, as {@link CompletionStage#handle} does, but in the context that
     * is current now, that of the request, whatever thread completes the stage.
     */
    private static <T, U> CompletableFuture<U> handleInContext(CompletionStage<T> stage,
                                                               BiFunction<T, @Nullable Throwable, U> handler) {
        PropagatedContext context = PropagatedContext.getOrEmpty();
        return stage.<U>handle((value, error) -> context.propagate(() -> handler.apply(value, error))).toCompletableFuture();
    }

    private CompletionStage<MutableHttpResponse<byte[]>> executeJson(byte[] body, HttpRequest<?> httpRequest, MediaType responseType) {
        Object json;
        try {
            json = graphQLJsonSerializer.deserialize(body, Object.class);
        } catch (RuntimeException e) {
            throw new GraphQLRequestException(BAD_REQUEST, "Invalid JSON in GraphQL request body");
        }
        if (json instanceof List<?> batch) {
            return executeBatch(batch, httpRequest, responseType);
        }
        if (!(json instanceof Map<?, ?> map)) {
            throw new GraphQLRequestException(BAD_REQUEST, "The GraphQL request body must be a JSON object");
        }
        MutableHttpResponse<byte[]> httpResponse = HttpResponse.ok();
        return execute(fromJson(map, httpRequest, httpResponse), httpResponse, responseType);
    }

    private CompletableFuture<MutableHttpResponse<byte[]>> execute(GraphQLRequest request,
                                                                 MutableHttpResponse<byte[]> httpResponse,
                                                                 MediaType responseType) {
        CompletionStage<ExecutionResult> stage = executeSafely(request);
        CompletableFuture<MutableHttpResponse<byte[]>> response = handleInContext(stage, (result, e) -> {
            if (e != null) {
                return statusMapper.failed(httpResponse, e);
            }
            int status = statusMapper.status(result, request, responseType);
            if (status == HttpStatus.METHOD_NOT_ALLOWED.getCode()) {
                httpResponse.header(HttpHeaders.ALLOW, HttpMethod.POST.name());
            }
            return statusMapper.respond(httpResponse, status, responseType, result.toSpecification());
        });
        propagateCancellation(response, stage);
        return response;
    }

    private CompletionStage<ExecutionResult> executeSafely(GraphQLRequest request) {
        try {
            return executor.execute(request);
        } catch (Throwable e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private CompletionStage<MutableHttpResponse<byte[]>> executeBatch(List<?> batch, HttpRequest<?> httpRequest, MediaType responseType) {
        GraphQLHttpConfiguration.BatchingConfiguration batching = httpConfiguration.getBatching();
        if (!batching.isEnabled()) {
            throw new GraphQLRequestException(BAD_REQUEST, "Batched GraphQL requests are not enabled");
        }
        if (batch.size() > batching.getMaxSize()) {
            throw new GraphQLRequestException(BAD_REQUEST, "Batched GraphQL request has " + batch.size()
                    + " operations, more than the maximum of " + batching.getMaxSize());
        }
        MutableHttpResponse<byte[]> httpResponse = HttpResponse.ok();
        List<Map<String, Object>> results = new ArrayList<>(batch.size());
        AtomicBoolean cancelled = new AtomicBoolean();
        AtomicReference<@Nullable CompletionStage<?>> currentItem = new AtomicReference<>();
        // the operations run one after another, in order, since a later one may depend on an earlier
        // mutation, and each on the thread that completed the one before it
        PropagatedContext context = PropagatedContext.getOrEmpty();
        CompletionStage<Void> chain = CompletableFuture.completedFuture(null);
        for (Object item : batch) {
            chain = chain.thenCompose(ignored -> {
                if (cancelled.get()) {
                    return CompletableFuture.failedFuture(new CancellationException());
                }
                return context.propagate(() -> executeBatchItem(item, httpRequest, httpResponse, currentItem, cancelled));
            }).thenAccept(results::add);
        }
        CompletableFuture<MutableHttpResponse<byte[]>> response = handleInContext(chain, (ignored, e) -> {
            if (e != null) {
                return statusMapper.failed(httpResponse, e);
            }
            return statusMapper.respond(httpResponse, HttpStatus.OK.getCode(), responseType, results);
        });
        response.whenComplete((r, e) -> {
            if (e instanceof CancellationException) {
                cancelled.set(true);
                CompletionStage<?> inFlight = currentItem.get();
                if (inFlight != null) {
                    cancelQuietly(inFlight);
                }
            }
        });
        return response;
    }

    /**
     * Executes an operation of a batch, and makes its execution the current item: the stage that
     * cancelling the batch cancels, rather than the stage that converts its result, which cancelling
     * would leave the operation running.
     */
    private CompletionStage<Map<String, Object>> executeBatchItem(Object item,
                                                                 HttpRequest<?> httpRequest,
                                                                 MutableHttpResponse<byte[]> httpResponse,
                                                                 AtomicReference<@Nullable CompletionStage<?>> currentItem,
                                                                 AtomicBoolean cancelled) {
        try {
            if (!(item instanceof Map<?, ?> map)) {
                throw new GraphQLRequestException(BAD_REQUEST, "Each batched GraphQL request must be a JSON object");
            }
            CompletionStage<ExecutionResult> execution = executeSafely(fromJson(map, httpRequest, httpResponse));
            currentItem.set(execution);
            if (cancelled.get()) {
                cancelQuietly(execution);
            }
            // an operation that fails, e.g. that an interceptor refuses, gets an error result in its
            // place, so that the results of the operations before it, perhaps committed mutations,
            // are kept and the operations after it still run
            return handleInContext(execution, (result, e) -> {
                if (e == null) {
                    return result.toSpecification();
                }
                Throwable cause = GraphQLErrorMapper.unwrap(e);
                if (cause instanceof CancellationException cancellation) {
                    throw cancellation;
                }
                return statusMapper.failedItem(cause);
            });
        } catch (GraphQLRequestException e) {
            return CompletableFuture.completedFuture(GraphQLHttpStatusMapper.errors(e.getMessage()));
        }
    }

    private static void propagateCancellation(CompletableFuture<?> downstream, CompletionStage<?> upstream) {
        downstream.whenComplete((r, e) -> {
            if (e instanceof CancellationException) {
                cancelQuietly(upstream);
            }
        });
    }

    private static void propagateCancellation(CompletableFuture<?> downstream, AtomicReference<CompletionStage<?>> upstream) {
        downstream.whenComplete((r, e) -> {
            if (e instanceof CancellationException) {
                cancelQuietly(upstream.get());
            }
        });
    }

    private static void cancelQuietly(CompletionStage<?> upstream) {
        try {
            upstream.toCompletableFuture().cancel(false);
        } catch (UnsupportedOperationException _) {
            // custom CompletionStage implementations may not support conversion
        }
    }

    private CompletionStage<MutableHttpResponse<byte[]>> executeMultipartRequest(Map<String, CompletedPart> parts,
                                                                                 HttpRequest<?> httpRequest,
                                                                                 MediaType responseType) {
        byte[] operationsJson = GraphQLMultipartParser.partToBytes(GraphQLMultipartParser.getRequiredPart(parts, "operations"));
        Object operations;
        try {
            operations = graphQLJsonSerializer.deserialize(operationsJson, Object.class);
        } catch (RuntimeException _) {
            throw new GraphQLRequestException(BAD_REQUEST, "Invalid JSON in GraphQL request body");
        }
        if (!(operations instanceof Map<?, ?> operationsMap)) {
            throw new GraphQLRequestException(BAD_REQUEST, "The multipart operations field must be a JSON object");
        }
        String query = requiredQuery(operationsMap.get(QUERY));
        Map<String, @Nullable Object> variables = objectParameter(VARIABLES, operationsMap.get(VARIABLES));
        Map<String, @Nullable Object> requestVariables = variables == null ? new LinkedHashMap<>() : new LinkedHashMap<>(variables);
        Map<String, Object> multipartMapping = decodeObject("map",
                GraphQLMultipartParser.partToBytes(GraphQLMultipartParser.getRequiredPart(parts, "map")));
        GraphQLMultipartParser.applyMapping(multipartMapping, parts, requestVariables);
        MutableHttpResponse<byte[]> httpResponse = HttpResponse.ok();
        GraphQLRequest request = graphQLRequest(query,
                stringParameter(OPERATION_NAME, operationsMap.get(OPERATION_NAME)),
                requestVariables, objectParameter(EXTENSIONS, operationsMap.get(EXTENSIONS)),
                POST_OPERATIONS, httpRequest, httpResponse);
        return execute(request, httpResponse, responseType);
    }

    private GraphQLRequest fromJson(Map<?, ?> json, HttpRequest<?> httpRequest, MutableHttpResponse<byte[]> httpResponse) {
        return graphQLRequest(
                requiredQuery(json.get(QUERY)),
                stringParameter(OPERATION_NAME, json.get(OPERATION_NAME)),
                objectParameter(VARIABLES, json.get(VARIABLES)),
                objectParameter(EXTENSIONS, json.get(EXTENSIONS)),
                POST_OPERATIONS, httpRequest, httpResponse);
    }

    private static GraphQLRequest graphQLRequest(String query,
                                                 @Nullable String operationName,
                                                 @Nullable Map<String, @Nullable Object> variables,
                                                 @Nullable Map<String, Object> extensions,
                                                 Set<OperationDefinition.Operation> allowedOperations,
                                                 HttpRequest<?> httpRequest,
                                                 MutableHttpResponse<byte[]> httpResponse) {
        return GraphQLRequest.builder(query)
                .operationName(operationName)
                .variables(variables)
                .extensions(extensions)
                .allowedOperations(allowedOperations)
                .locale(httpRequest.getLocale().orElse(null))
                .httpRequest(httpRequest)
                .httpResponse(httpResponse)
                .transport(GraphQLRequest.Transport.HTTP)
                .build();
    }

    private static String requiredQuery(@Nullable Object query) {
        if (query == null) {
            // versions before 6.0 executed a POST request without a query as an empty document
            throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "The query parameter is required", true);
        }
        if (query instanceof String document) {
            return document;
        }
        throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "The query parameter must be a string");
    }

    private static @Nullable String stringParameter(String name, @Nullable Object value) {
        if (value == null || value instanceof String) {
            return (String) value;
        }
        throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "The " + name + " parameter must be a string");
    }

    private static @Nullable Map<String, @Nullable Object> objectParameter(String name, @Nullable Object value) {
        return value == null ? null : jsonObject(name, value);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, @Nullable Object> jsonObject(String name, Object value) {
        if (value instanceof Map<?, ?> map) {
            return (Map<String, @Nullable Object>) map;
        }
        throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "The " + name + " parameter must be a JSON object");
    }

    private @Nullable Map<String, Object> decodeParameter(String name, @Nullable String value) {
        // the GraphQL over HTTP specification treats an empty optional parameter as omitted
        if (value == null || value.isEmpty()) {
            return null;
        }
        return decodeObject(name, value.getBytes(StandardCharsets.UTF_8));
    }

    private Map<String, Object> decodeObject(String name, byte[] value) {
        Object decoded;
        try {
            decoded = graphQLJsonSerializer.deserialize(value, Object.class);
        } catch (RuntimeException e) {
            throw new GraphQLRequestException(BAD_REQUEST, "Invalid JSON in the GraphQL " + name + " parameter");
        }
        return jsonObject(name, decoded);
    }

    private static @Nullable String emptyToNull(@Nullable String value) {
        return value == null || value.isEmpty() ? null : value;
    }
}
