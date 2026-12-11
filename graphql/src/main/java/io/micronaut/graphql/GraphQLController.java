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
import graphql.ErrorType;
import graphql.ExecutionResult;
import graphql.GraphQLError;
import graphql.language.OperationDefinition;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.ServerHttpRequest;
import io.micronaut.http.body.AvailableByteBody;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.http.multipart.CompletedFileUpload;
import io.micronaut.http.multipart.CompletedPart;
import io.micronaut.http.sse.Event;
import io.micronaut.http.server.multipart.MultipartBody;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

import static io.micronaut.graphql.GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON;
import static io.micronaut.graphql.GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON_TYPE;
import static io.micronaut.graphql.GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON_UTF8;
import static io.micronaut.graphql.GraphQLMediaType.APPLICATION_JSON_UTF8;
import static io.micronaut.http.HttpStatus.BAD_REQUEST;
import static io.micronaut.http.HttpStatus.UNPROCESSABLE_ENTITY;
import static io.micronaut.http.HttpStatus.UNSUPPORTED_MEDIA_TYPE;
import static io.micronaut.http.MediaType.ALL;
import static io.micronaut.http.MediaType.APPLICATION_GRAPHQL_TYPE;
import static io.micronaut.http.MediaType.APPLICATION_JSON;
import static io.micronaut.http.MediaType.APPLICATION_JSON_TYPE;
import static io.micronaut.http.MediaType.MULTIPART_FORM_DATA;
import static io.micronaut.http.MediaType.TEXT_EVENT_STREAM;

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

    private static final Logger LOG = LoggerFactory.getLogger(GraphQLController.class);
    private static final Set<OperationDefinition.Operation> GET_OPERATIONS = EnumSet.of(OperationDefinition.Operation.QUERY);
    private static final Set<OperationDefinition.Operation> POST_OPERATIONS = EnumSet.of(
            OperationDefinition.Operation.QUERY, OperationDefinition.Operation.MUTATION);
    private static final Set<OperationDefinition.Operation> SSE_OPERATIONS = EnumSet.allOf(OperationDefinition.Operation.class);
    private static final int MIN_SUCCESS = 200;
    private static final int MAX_SUCCESS = 299;
    private static final int PARTIAL_SUCCESS = 294;
    private static final String QUERY = "query";
    private static final String OPERATION_NAME = "operationName";
    private static final String VARIABLES = "variables";
    private static final String EXTENSIONS = "extensions";
    private static final String DOCUMENT_ID = "documentId";
    private static final String PERSISTED_QUERY = "persistedQuery";

    private final GraphQLExecutor executor;
    private final GraphQLJsonSerializer graphQLJsonSerializer;
    private final GraphQLHttpConfiguration httpConfiguration;

    /**
     * Default constructor.
     *
     * @param executor              the {@link GraphQLExecutor} instance
     * @param graphQLJsonSerializer the {@link GraphQLJsonSerializer} instance
     * @param httpConfiguration     the {@link GraphQLHttpConfiguration} instance
     * @since 6.0.0
     */
    public GraphQLController(
            GraphQLExecutor executor,
            GraphQLJsonSerializer graphQLJsonSerializer,
            GraphQLHttpConfiguration httpConfiguration) {
        this.executor = executor;
        this.graphQLJsonSerializer = graphQLJsonSerializer;
        this.httpConfiguration = httpConfiguration;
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
     * @param documentId    the identifier of a persisted document, sent instead of the document
     * @param httpRequest   the HTTP request
     * @return the GraphQL response
     */
    @Get(produces = {APPLICATION_GRAPHQL_RESPONSE_JSON, APPLICATION_JSON, ALL})
    public CompletionStage<MutableHttpResponse<byte[]>> get(
            @Nullable @QueryValue(QUERY) String query,
            @Nullable @QueryValue(OPERATION_NAME) String operationName,
            @Nullable @QueryValue(VARIABLES) String variables,
            @Nullable @QueryValue(EXTENSIONS) String extensions,
            @Nullable @QueryValue(DOCUMENT_ID) String documentId,
            HttpRequest<?> httpRequest) {
        MediaType responseType = negotiate(httpRequest);
        if (responseType == null) {
            return CompletableFuture.completedFuture(notAcceptable());
        }
        try {
            Map<String, Object> extensionsMap = decodeParameter(EXTENSIONS, extensions);
            String id = emptyToNull(documentId);
            MutableHttpResponse<byte[]> httpResponse = HttpResponse.ok();
            GraphQLRequest request = graphQLRequest(document(query, id, extensionsMap), id, emptyToNull(operationName),
                    decodeParameter(VARIABLES, variables), extensionsMap,
                    GET_OPERATIONS, GraphQLRequest.Transport.HTTP, httpRequest, httpResponse);
            return execute(request, httpResponse, responseType);
        } catch (GraphQLRequestException e) {
            return CompletableFuture.completedFuture(requestError(e.getStatus(), e.getMessage()));
        }
    }

    /**
     * Handles GraphQL {@code POST} requests with an {@code application/json} body, or with an
     * {@code application/graphql} body holding the document. A JSON request whose {@code Accept}
     * header names {@code text/event-stream}, and prefers it to the JSON media types, is answered
     * with a stream of server-sent events, as {@link GraphQLHttpConfiguration.SseConfiguration}
     * describes.
     *
     * @param query         the GraphQL document, for an {@code application/graphql} request
     * @param operationName the name of the operation to execute, for an {@code application/graphql} request
     * @param variables     the JSON-encoded variables, for an {@code application/graphql} request
     * @param extensions    the JSON-encoded extensions, for an {@code application/graphql} request
     * @param httpRequest   the HTTP request
     * @return the GraphQL response
     */
    @Post(consumes = ALL, produces = {APPLICATION_GRAPHQL_RESPONSE_JSON, APPLICATION_JSON, TEXT_EVENT_STREAM, ALL})
    @SuppressWarnings({"unchecked", "rawtypes"})
    public CompletionStage<MutableHttpResponse<?>> post(
            @Nullable @QueryValue(QUERY) String query,
            @Nullable @QueryValue(OPERATION_NAME) String operationName,
            @Nullable @QueryValue(VARIABLES) String variables,
            @Nullable @QueryValue(EXTENSIONS) String extensions,
            HttpRequest<?> httpRequest) {
        if (httpConfiguration.getSse().isEnabled() && prefersEventStream(httpRequest)
                && APPLICATION_JSON_TYPE.equals(httpRequest.getContentType().orElse(null))) {
            return postEventStream(httpRequest);
        }
        return (CompletionStage) postResponse(query, operationName, variables, extensions, httpRequest);
    }

    private CompletionStage<MutableHttpResponse<byte[]>> postResponse(@Nullable String query,
                                                                      @Nullable String operationName,
                                                                      @Nullable String variables,
                                                                      @Nullable String extensions,
                                                                      HttpRequest<?> httpRequest) {
        MediaType responseType = negotiate(httpRequest);
        if (responseType == null) {
            return CompletableFuture.completedFuture(notAcceptable());
        }
        MediaType contentType = httpRequest.getContentType().orElse(null);
        boolean json = APPLICATION_JSON_TYPE.equals(contentType);
        // Any other request needs the "application/graphql" Content-Type. Without it, the
        // request could be one that a browser sends cross-origin, with cookies, without a CORS
        // preflight: a form post, a text/plain body, or a POST with no body at all.
        if (!json && !(httpConfiguration.isLegacyContentTypes() && APPLICATION_GRAPHQL_TYPE.equals(contentType))) {
            return CompletableFuture.completedFuture(requestError(UNSUPPORTED_MEDIA_TYPE, httpConfiguration.isLegacyContentTypes()
                    ? "GraphQL POST requests must use the " + APPLICATION_JSON + " or " + MediaType.APPLICATION_GRAPHQL + " content type"
                    : "GraphQL POST requests must use the " + APPLICATION_JSON + " content type"));
        }
        return readBody(httpRequest).thenCompose(body -> {
            try {
                if (json) {
                    return executeJson(body, httpRequest, responseType);
                }
                MutableHttpResponse<byte[]> httpResponse = HttpResponse.ok();
                GraphQLRequest request;
                if (query != null) {
                    // the document is in the query string, as for a GET request
                    request = graphQLRequest(query, emptyToNull(operationName), decodeParameter(VARIABLES, variables),
                            decodeParameter(EXTENSIONS, extensions), POST_OPERATIONS, httpRequest, httpResponse);
                } else {
                    request = graphQLRequest(new String(body, StandardCharsets.UTF_8), emptyToNull(operationName),
                            null, null, POST_OPERATIONS, httpRequest, httpResponse);
                }
                return execute(request, httpResponse, responseType);
            } catch (GraphQLRequestException e) {
                return CompletableFuture.completedFuture(requestError(e.getStatus(), e.getMessage()));
            }
        });
    }

    /**
     * Answers a JSON {@code POST} request that asks for {@code text/event-stream}, following the
     * distinct connections mode of the
     * <a href="https://github.com/enisdenjo/graphql-sse/blob/master/PROTOCOL.md">GraphQL over Server-Sent Events protocol</a>.
     * Each result of the operation is a {@code next} event, one for a query or a mutation and one
     * for each event of a subscription, and a {@code complete} event ends the stream. A request
     * that cannot be executed, such as one whose document does not validate, is answered as a
     * {@code POST} request that accepts {@code application/graphql-response+json} is.
     */
    private CompletionStage<MutableHttpResponse<?>> postEventStream(HttpRequest<?> httpRequest) {
        GraphQLHttpConfiguration.SseConfiguration sse = httpConfiguration.getSse();
        return readBody(httpRequest).thenCompose(body -> {
            MutableHttpResponse<byte[]> httpResponse = HttpResponse.ok();
            GraphQLRequest request;
            try {
                Object json;
                try {
                    json = graphQLJsonSerializer.deserialize(body, Object.class);
                } catch (RuntimeException e) {
                    throw new GraphQLRequestException(BAD_REQUEST, "Invalid JSON in GraphQL request body");
                }
                if (!(json instanceof Map<?, ?> map)) {
                    throw new GraphQLRequestException(BAD_REQUEST, "The GraphQL request body must be a JSON object");
                }
                request = fromJson(map, SSE_OPERATIONS, GraphQLRequest.Transport.SSE, httpRequest, httpResponse);
            } catch (GraphQLRequestException e) {
                return CompletableFuture.completedFuture(requestError(e.getStatus(), e.getMessage()));
            }
            return executeSafely(request).handle((result, e) -> {
                if (e != null) {
                    return failed(httpResponse, e);
                }
                if (!result.isDataPresent() && !result.getErrors().isEmpty()) {
                    // not executed: answered with a status, as a request for a JSON response is
                    return respond(httpResponse, status(result, request, APPLICATION_GRAPHQL_RESPONSE_JSON_TYPE),
                            APPLICATION_GRAPHQL_RESPONSE_JSON_TYPE, result.toSpecification());
                }
                return varyByAccept(httpResponse)
                        .contentType(MediaType.TEXT_EVENT_STREAM_TYPE)
                        .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                        .body(events(result, sse.getKeepAlive()));
            });
        });
    }

    private Flux<Event<String>> events(ExecutionResult result, @Nullable Duration keepAlive) {
        Flux<ExecutionResult> results = result.getData() instanceof Publisher<?> publisher
                ? Flux.from(publisher).map(ExecutionResult.class::cast)
                : Flux.just(result);
        Flux<Event<String>> events = results
                .map(next -> next(graphQLJsonSerializer.serialize(next.toSpecification())))
                .onErrorResume(e -> {
                    LOG.error("Error streaming GraphQL results: {}", e.getMessage(), e);
                    return Mono.just(next(graphQLJsonSerializer.serialize(
                            errors(GraphQLExecutionConfiguration.ErrorsConfiguration.DEFAULT_MESSAGE))));
                })
                // the empty data field of a complete event is written as "data:", without which a
                // client would not dispatch the event
                .concatWith(Mono.fromSupplier(() -> Event.of("").name("complete")));
        if (keepAlive == null || keepAlive.isZero() || keepAlive.isNegative()) {
            return events;
        }
        Sinks.Empty<Void> done = Sinks.empty();
        return events
                .doFinally(signal -> done.tryEmitEmpty())
                .mergeWith(Flux.interval(keepAlive, keepAlive)
                        // a client that reads slowly misses heartbeats rather than results
                        .onBackpressureDrop()
                        .map(tick -> keepAliveComment())
                        .takeUntilOther(done.asMono()));
    }

    private static Event<String> next(String json) {
        return Event.of(json).name("next");
    }

    /**
     * A comment that a client ignores, written without a data field, since an event with data,
     * even empty data, is dispatched.
     */
    private static Event<String> keepAliveComment() {
        return Event.of(Event.of("").comment("keep-alive"), (String) null);
    }

    private static CompletionStage<byte[]> readBody(HttpRequest<?> httpRequest) {
        if (httpRequest instanceof ServerHttpRequest<?> serverRequest) {
            // the body is decoded from the buffer it arrived in, without converting it to a String
            return serverRequest.byteBody().buffer().thenApply(AvailableByteBody::toByteArray);
        }
        return CompletableFuture.completedFuture(httpRequest.getBody(byte[].class).orElse(new byte[0]));
    }

    /**
     * Handles GraphQL {@code POST} multipart requests, following the
     * <a href="https://github.com/jaydenseric/graphql-multipart-request-spec">GraphQL multipart request specification</a>.
     *
     * @param body        the multipart request body
     * @param httpRequest the HTTP request
     * @return the GraphQL response
     */
    @ExecuteOn(TaskExecutors.BLOCKING)
    @Post(consumes = MULTIPART_FORM_DATA, produces = {APPLICATION_GRAPHQL_RESPONSE_JSON, APPLICATION_JSON, ALL})
    public CompletionStage<MutableHttpResponse<byte[]>> postMultipart(@Body MultipartBody body, HttpRequest<?> httpRequest) {
        MediaType responseType = negotiate(httpRequest);
        if (responseType == null) {
            return CompletableFuture.completedFuture(notAcceptable());
        }
        try {
            checkMultipartAccepted(httpRequest);
        } catch (GraphQLRequestException e) {
            return CompletableFuture.completedFuture(requestError(e.getStatus(), e.getMessage()));
        }
        return Flux.from(body)
                .collectMap(CompletedPart::getName, Function.<CompletedPart>identity())
                .toFuture()
                .thenCompose(parts -> {
                    try {
                        return executeMultipartRequest(parts, httpRequest, responseType);
                    } catch (GraphQLRequestException e) {
                        return CompletableFuture.completedFuture(requestError(e.getStatus(), e.getMessage()));
                    }
                });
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

    private CompletionStage<MutableHttpResponse<byte[]>> execute(GraphQLRequest request,
                                                                 MutableHttpResponse<byte[]> httpResponse,
                                                                 MediaType responseType) {
        return executeSafely(request).handle((result, e) -> {
            if (e != null) {
                return failed(httpResponse, e);
            }
            int status = status(result, request, responseType);
            if (status == HttpStatus.METHOD_NOT_ALLOWED.getCode()) {
                httpResponse.header(HttpHeaders.ALLOW, HttpMethod.POST.name());
            }
            return respond(httpResponse, status, responseType, result.toSpecification());
        });
    }

    private CompletionStage<ExecutionResult> executeSafely(GraphQLRequest request) {
        try {
            return executor.execute(request);
        } catch (RuntimeException e) {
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
        // the operations run one after another, in order, since a later one may depend on an earlier mutation
        CompletionStage<Void> chain = CompletableFuture.completedFuture(null);
        for (Object item : batch) {
            chain = chain.thenCompose(ignored -> executeBatchItem(item, httpRequest, httpResponse)).thenAccept(results::add);
        }
        return chain.handle((ignored, e) -> {
            if (e != null) {
                return failed(httpResponse, e);
            }
            return respond(httpResponse, HttpStatus.OK.getCode(), responseType, results);
        });
    }

    private CompletionStage<Map<String, Object>> executeBatchItem(Object item, HttpRequest<?> httpRequest, MutableHttpResponse<byte[]> httpResponse) {
        try {
            if (!(item instanceof Map<?, ?> map)) {
                throw new GraphQLRequestException(BAD_REQUEST, "Each batched GraphQL request must be a JSON object");
            }
            return executeSafely(fromJson(map, httpRequest, httpResponse)).thenApply(ExecutionResult::toSpecification);
        } catch (GraphQLRequestException e) {
            return CompletableFuture.completedFuture(errors(e.getMessage()));
        }
    }

    private void checkMultipartAccepted(HttpRequest<?> httpRequest) {
        GraphQLHttpConfiguration.MultipartConfiguration multipartConfiguration = httpConfiguration.getMultipart();
        if (!multipartConfiguration.isEnabled()) {
            throw new GraphQLRequestException(UNSUPPORTED_MEDIA_TYPE, "GraphQL multipart requests are not enabled");
        }
        if (multipartConfiguration.isRequirePreflightHeader() && !hasPreflightHeader(httpRequest, multipartConfiguration)) {
            // multipart/form-data is a content type that a browser sends cross-origin without a
            // CORS preflight, so a page on another origin could otherwise submit a mutation with
            // the user's cookies. A browser only sends a custom header after a preflight.
            throw new GraphQLRequestException(BAD_REQUEST, "GraphQL multipart requests must include a non-empty "
                    + String.join(", ", multipartConfiguration.getPreflightHeaders()) + " header");
        }
    }

    private CompletionStage<MutableHttpResponse<byte[]>> executeMultipartRequest(Map<String, CompletedPart> parts,
                                                                                 HttpRequest<?> httpRequest,
                                                                                 MediaType responseType) {
        byte[] operationsJson = partToBytes(getRequiredPart(parts, "operations"));
        Object operations;
        try {
            operations = graphQLJsonSerializer.deserialize(operationsJson, Object.class);
        } catch (RuntimeException _) {
            throw new GraphQLRequestException(BAD_REQUEST, "Invalid JSON in GraphQL request body");
        }
        if (!(operations instanceof Map<?, ?> operationsMap)) {
            throw new GraphQLRequestException(BAD_REQUEST, "The multipart operations field must be a JSON object");
        }
        Map<String, Object> extensions = objectParameter(EXTENSIONS, operationsMap.get(EXTENSIONS));
        String documentId = emptyToNull(stringParameter(DOCUMENT_ID, operationsMap.get(DOCUMENT_ID)));
        String query = document(operationsMap.get(QUERY), documentId, extensions);
        Map<String, Object> variables = objectParameter(VARIABLES, operationsMap.get(VARIABLES));
        Map<String, Object> requestVariables = variables == null ? new LinkedHashMap<>() : new LinkedHashMap<>(variables);
        Map<String, Object> multipartMapping = decodeObject("map", partToBytes(getRequiredPart(parts, "map")));
        for (Map.Entry<String, Object> entry : multipartMapping.entrySet()) {
            CompletedPart rawPart = getRequiredPart(parts, entry.getKey());
            if (!(rawPart instanceof CompletedFileUpload uploadedPart)) {
                throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Multipart field is not a file upload: " + entry.getKey());
            }
            for (String variablePath : asVariablePaths(entry.getValue())) {
                injectMultipartVariable(requestVariables, variablePath, uploadedPart);
            }
        }
        MutableHttpResponse<byte[]> httpResponse = HttpResponse.ok();
        GraphQLRequest request = graphQLRequest(query, documentId,
                stringParameter(OPERATION_NAME, operationsMap.get(OPERATION_NAME)),
                requestVariables, extensions,
                POST_OPERATIONS, GraphQLRequest.Transport.HTTP, httpRequest, httpResponse);
        return execute(request, httpResponse, responseType);
    }

    private GraphQLRequest fromJson(Map<?, ?> json, HttpRequest<?> httpRequest, MutableHttpResponse<byte[]> httpResponse) {
        return fromJson(json, POST_OPERATIONS, GraphQLRequest.Transport.HTTP, httpRequest, httpResponse);
    }

    private static GraphQLRequest fromJson(Map<?, ?> json,
                                           Set<OperationDefinition.Operation> allowedOperations,
                                           GraphQLRequest.Transport transport,
                                           HttpRequest<?> httpRequest,
                                           MutableHttpResponse<byte[]> httpResponse) {
        Map<String, Object> extensions = objectParameter(EXTENSIONS, json.get(EXTENSIONS));
        String documentId = emptyToNull(stringParameter(DOCUMENT_ID, json.get(DOCUMENT_ID)));
        return graphQLRequest(
                document(json.get(QUERY), documentId, extensions),
                documentId,
                stringParameter(OPERATION_NAME, json.get(OPERATION_NAME)),
                objectParameter(VARIABLES, json.get(VARIABLES)),
                extensions,
                allowedOperations, transport, httpRequest, httpResponse);
    }

    /**
     * @return the document of a request, which is empty when the request names a persisted
     * document instead, by a document identifier or by the hash of an automatic persisted query
     */
    private static String document(@Nullable Object query, @Nullable String documentId, @Nullable Map<String, Object> extensions) {
        if (query != null && documentId != null) {
            // whether persisted documents are turned on or not, the request is ambiguous
            throw new GraphQLRequestException(BAD_REQUEST, "A request cannot have both a query and a documentId");
        }
        if (query == null && (documentId != null || extensions != null && extensions.get(PERSISTED_QUERY) != null)) {
            return "";
        }
        return requiredQuery(query);
    }

    private static GraphQLRequest graphQLRequest(String query,
                                                 @Nullable String operationName,
                                                 @Nullable Map<String, Object> variables,
                                                 @Nullable Map<String, Object> extensions,
                                                 Set<OperationDefinition.Operation> allowedOperations,
                                                 HttpRequest<?> httpRequest,
                                                 MutableHttpResponse<byte[]> httpResponse) {
        return graphQLRequest(query, null, operationName, variables, extensions, allowedOperations,
                GraphQLRequest.Transport.HTTP, httpRequest, httpResponse);
    }

    private static GraphQLRequest graphQLRequest(String query,
                                                 @Nullable String documentId,
                                                 @Nullable String operationName,
                                                 @Nullable Map<String, Object> variables,
                                                 @Nullable Map<String, Object> extensions,
                                                 Set<OperationDefinition.Operation> allowedOperations,
                                                 GraphQLRequest.Transport transport,
                                                 HttpRequest<?> httpRequest,
                                                 MutableHttpResponse<byte[]> httpResponse) {
        return GraphQLRequest.builder(query)
                .documentId(documentId)
                .operationName(operationName)
                .variables(variables)
                .extensions(extensions)
                .allowedOperations(allowedOperations)
                .locale(httpRequest.getLocale().orElse(null))
                .httpRequest(httpRequest)
                .httpResponse(httpResponse)
                .transport(transport)
                .build();
    }

    private static String requiredQuery(@Nullable Object query) {
        if (query == null) {
            throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "The query parameter is required");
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

    @SuppressWarnings("unchecked")
    private static @Nullable Map<String, Object> objectParameter(String name, @Nullable Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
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
        Map<String, Object> map = objectParameter(name, decoded);
        return map == null ? Map.of() : map;
    }

    private static @Nullable String emptyToNull(@Nullable String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    /**
     * The status of a result, as the GraphQL over HTTP specification gives it: a result with data
     * is a success, and a result without data is a request error, by the kind of error.
     */
    private int status(ExecutionResult result, GraphQLRequest request, MediaType responseType) {
        boolean get = HttpMethod.GET.equals(request.getHttpRequest() == null ? null : request.getHttpRequest().getMethod());
        if (!result.isDataPresent() && get && hasError(result, GraphQLErrorType.OPERATION_NOT_ALLOWED)) {
            // the method is wrong for the operation, which legacy status codes do not hide
            return HttpStatus.METHOD_NOT_ALLOWED.getCode();
        }
        if (httpConfiguration.isLegacyStatusCodes() && APPLICATION_JSON_TYPE.equals(responseType)) {
            return HttpStatus.OK.getCode();
        }
        if (result.isDataPresent()) {
            return result.getErrors().isEmpty() ? HttpStatus.OK.getCode() : httpConfiguration.getPartialSuccessStatus();
        }
        for (GraphQLError error : result.getErrors()) {
            ErrorClassification classification = error.getErrorType();
            if (classification == ErrorType.InvalidSyntax) {
                return BAD_REQUEST.getCode();
            }
            if (classification == GraphQLErrorType.OPERATION_NOT_ALLOWED) {
                return UNPROCESSABLE_ENTITY.getCode();
            }
            if (classification == GraphQLErrorType.TIMEOUT) {
                return HttpStatus.SERVICE_UNAVAILABLE.getCode();
            }
        }
        // validation, an operation that cannot be determined, variables that cannot be coerced, a limit
        return UNPROCESSABLE_ENTITY.getCode();
    }

    private static boolean hasError(ExecutionResult result, ErrorClassification classification) {
        for (GraphQLError error : result.getErrors()) {
            if (error.getErrorType() == classification) {
                return true;
            }
        }
        return false;
    }

    private MutableHttpResponse<byte[]> respond(MutableHttpResponse<byte[]> httpResponse, int status, MediaType responseType, Object body) {
        boolean success = status >= MIN_SUCCESS && status <= MAX_SUCCESS;
        // a client that only accepts application/json gets that label on a success; an error keeps
        // the GraphQL response media type, as the GraphQL over HTTP specification requires
        MediaType contentType = success && APPLICATION_JSON_TYPE.equals(responseType) ? APPLICATION_JSON_UTF8 : APPLICATION_GRAPHQL_RESPONSE_JSON_UTF8;
        if (status == PARTIAL_SUCCESS) {
            httpResponse.status(status, "Partial Success");
        } else {
            httpResponse.status(status);
        }
        return varyByAccept(httpResponse)
                .contentType(contentType)
                .body(graphQLJsonSerializer.serializeToBytes(body));
    }

    private MutableHttpResponse<byte[]> requestError(HttpStatus status, String message) {
        return requestError(HttpResponse.status(status), status, message);
    }

    private MutableHttpResponse<byte[]> requestError(MutableHttpResponse<byte[]> httpResponse, HttpStatus status, String message) {
        return varyByAccept(httpResponse.status(status))
                .contentType(APPLICATION_GRAPHQL_RESPONSE_JSON_UTF8)
                .body(graphQLJsonSerializer.serializeToBytes(errors(message)));
    }

    /**
     * Declares that the response depends on the {@code Accept} header, which picks its media type,
     * so that a cache does not serve one representation to a client that asked for the other. The
     * {@code Vary} values already on the response are kept.
     */
    private static MutableHttpResponse<byte[]> varyByAccept(MutableHttpResponse<byte[]> httpResponse) {
        for (String value : httpResponse.getHeaders().getAll(HttpHeaders.VARY)) {
            for (String field : value.split(",")) {
                String name = field.trim();
                if (name.equals("*") || name.equalsIgnoreCase(HttpHeaders.ACCEPT)) {
                    return httpResponse;
                }
            }
        }
        httpResponse.getHeaders().add(HttpHeaders.VARY, HttpHeaders.ACCEPT);
        return httpResponse;
    }

    private MutableHttpResponse<byte[]> notAcceptable() {
        return requestError(HttpStatus.NOT_ACCEPTABLE, "The response can only be "
                + APPLICATION_GRAPHQL_RESPONSE_JSON + " or " + APPLICATION_JSON);
    }

    /**
     * Builds the error response on the response the request was given, so that headers an
     * interceptor set before failing, such as a {@code WWW-Authenticate} challenge, reach the client.
     */
    private MutableHttpResponse<byte[]> failed(MutableHttpResponse<byte[]> httpResponse, Throwable e) {
        Throwable cause = e;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        if (cause instanceof GraphQLRequestException requestException) {
            return requestError(httpResponse, requestException.getStatus(), requestException.getMessage());
        }
        if (cause instanceof HttpStatusException statusException) {
            // thrown by an interceptor, for example to refuse an unauthenticated request
            return requestError(httpResponse, statusException.getStatus(), statusException.getMessage());
        }
        LOG.error("Error executing GraphQL request: {}", cause.getMessage(), cause);
        return requestError(httpResponse, HttpStatus.INTERNAL_SERVER_ERROR, GraphQLExecutionConfiguration.ErrorsConfiguration.DEFAULT_MESSAGE);
    }

    private static Map<String, Object> errors(String message) {
        return Map.of("errors", List.of(Map.of("message", message)));
    }

    /**
     * Picks the response media type from the {@code Accept} header: the one the client prefers,
     * {@code application/graphql-response+json} on a tie or without the header, and {@code null}
     * when the client accepts neither.
     */
    private static @Nullable MediaType negotiate(HttpRequest<?> httpRequest) {
        Collection<MediaType> accept = httpRequest.accept();
        if (accept.isEmpty()) {
            return APPLICATION_GRAPHQL_RESPONSE_JSON_TYPE;
        }
        BigDecimal graphQLResponse = quality(accept, APPLICATION_GRAPHQL_RESPONSE_JSON_TYPE);
        BigDecimal json = quality(accept, APPLICATION_JSON_TYPE);
        if (graphQLResponse.signum() <= 0 && json.signum() <= 0) {
            return null;
        }
        return json.compareTo(graphQLResponse) > 0 ? APPLICATION_JSON_TYPE : APPLICATION_GRAPHQL_RESPONSE_JSON_TYPE;
    }

    /**
     * Whether the client asks for a stream of server-sent events: its {@code Accept} header names
     * {@code text/event-stream} itself, not through a wildcard, and gives it at least the quality
     * of the JSON media types.
     */
    private static boolean prefersEventStream(HttpRequest<?> httpRequest) {
        Collection<MediaType> accept = httpRequest.accept();
        BigDecimal eventStream = BigDecimal.ZERO;
        for (MediaType range : accept) {
            if (range.getName().equalsIgnoreCase(MediaType.TEXT_EVENT_STREAM)) {
                eventStream = range.getQualityAsNumber();
            }
        }
        return eventStream.signum() > 0
                && eventStream.compareTo(quality(accept, APPLICATION_GRAPHQL_RESPONSE_JSON_TYPE)) >= 0
                && eventStream.compareTo(quality(accept, APPLICATION_JSON_TYPE)) >= 0;
    }

    /**
     * The quality the client gives a media type: that of the most specific range that matches it.
     */
    private static BigDecimal quality(Collection<MediaType> accept, MediaType type) {
        BigDecimal quality = BigDecimal.ZERO;
        int specificity = -1;
        for (MediaType range : accept) {
            int rangeSpecificity;
            if (range.getName().equalsIgnoreCase(type.getName())) {
                rangeSpecificity = 2;
            } else if (range.getType().equalsIgnoreCase(type.getType()) && "*".equals(range.getSubtype())) {
                rangeSpecificity = 1;
            } else if ("*".equals(range.getType())) {
                rangeSpecificity = 0;
            } else {
                continue;
            }
            if (rangeSpecificity > specificity) {
                specificity = rangeSpecificity;
                quality = range.getQualityAsNumber();
            }
        }
        return quality;
    }

    private static boolean hasPreflightHeader(HttpRequest<?> httpRequest,
                                              GraphQLHttpConfiguration.MultipartConfiguration configuration) {
        for (String header : configuration.getPreflightHeaders()) {
            String value = httpRequest.getHeaders().get(header);
            if (value != null && !value.isBlank()) {
                return true;
            }
        }
        return false;
    }

    private static byte[] partToBytes(CompletedPart part) {
        try {
            return part.getBytes();
        } catch (IOException _) {
            throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Could not process multipart field: " + part.getName());
        }
    }

    private CompletedPart getRequiredPart(Map<String, CompletedPart> parts, String name) {
        CompletedPart part = parts.get(name);
        if (part == null) {
            throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Missing multipart field: " + name);
        }
        return part;
    }

    private List<String> asVariablePaths(Object mappingValue) {
        if (mappingValue instanceof String mappingPath) {
            return List.of(mappingPath);
        }
        if (mappingValue instanceof List<?> mappingPaths) {
            List<String> variablePaths = new ArrayList<>(mappingPaths.size());
            for (Object mappingPath : mappingPaths) {
                if (mappingPath instanceof String stringPath) {
                    variablePaths.add(stringPath);
                    continue;
                }
                throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Invalid multipart mapping payload");
            }
            return variablePaths;
        }
        throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Invalid multipart mapping payload");
    }

    @SuppressWarnings("unchecked")
    private void injectMultipartVariable(Map<String, Object> variables, String variablePath, CompletedPart part) {
        String[] pathSegments = variablePath.split("\\.");
        if (pathSegments.length < 2 || !"variables".equals(pathSegments[0])) {
            throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Unsupported multipart variable path: " + variablePath);
        }

        Object current = variables;
        for (int i = 1; i < pathSegments.length - 1; i++) {
            String segment = pathSegments[i];
            if (current instanceof Map<?, ?> currentMap) {
                if (!currentMap.containsKey(segment)) {
                    throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Unknown multipart variable path: " + variablePath);
                }
                current = ((Map<String, Object>) currentMap).get(segment);
            } else if (current instanceof List<?> currentList) {
                current = currentList.get(parsePathIndex(segment, currentList.size(), variablePath));
            } else {
                throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Unknown multipart variable path: " + variablePath);
            }
        }

        String leafSegment = pathSegments[pathSegments.length - 1];
        if (current instanceof Map<?, ?> currentMap) {
            replaceMultipartMapLeaf((Map<String, Object>) currentMap, leafSegment, variablePath, part);
            return;
        }
        if (current instanceof List<?> currentList) {
            replaceMultipartListLeaf((List<Object>) currentList, leafSegment, variablePath, part);
            return;
        }
        throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Unknown multipart variable path: " + variablePath);
    }

    private void replaceMultipartMapLeaf(Map<String, Object> currentMap, String leafSegment, String variablePath, CompletedPart part) {
        Object existing = currentMap.get(leafSegment);
        if (existing != null || !currentMap.containsKey(leafSegment)) {
            throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Invalid multipart variable path: " + variablePath);
        }
        currentMap.put(leafSegment, part);
    }

    private void replaceMultipartListLeaf(List<Object> currentList, String leafSegment, String variablePath, CompletedPart part) {
        int index = parsePathIndex(leafSegment, currentList.size(), variablePath);
        if (currentList.get(index) != null) {
            throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Invalid multipart variable path: " + variablePath);
        }
        currentList.set(index, part);
    }

    private int parsePathIndex(String segment, int size, String variablePath) {
        try {
            int index = Integer.parseInt(segment);
            if (index < 0 || index >= size) {
                throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Unknown multipart variable path: " + variablePath);
            }
            return index;
        } catch (NumberFormatException _) {
            throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Unknown multipart variable path: " + variablePath);
        }
    }
}
