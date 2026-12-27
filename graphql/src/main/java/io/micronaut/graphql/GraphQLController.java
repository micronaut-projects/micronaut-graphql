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
import graphql.incremental.IncrementalExecutionResult;
import graphql.language.OperationDefinition;
import io.micronaut.core.value.OptionalValues;
import graphql.parser.Parser;
import graphql.parser.ParserEnvironment;
import graphql.parser.ParserOptions;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.graphql.GraphQLStreamWriter.EventStreamPreference;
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
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.nio.channels.ClosedChannelException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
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
@RequiresGraphQL
public class GraphQLController {

    private static final Set<OperationDefinition.Operation> GET_OPERATIONS = EnumSet.of(OperationDefinition.Operation.QUERY);
    private static final Set<OperationDefinition.Operation> POST_OPERATIONS = EnumSet.of(
            OperationDefinition.Operation.QUERY, OperationDefinition.Operation.MUTATION);
    private static final Set<OperationDefinition.Operation> SSE_OPERATIONS = EnumSet.allOf(OperationDefinition.Operation.class);
    private static final String CONTENT_TYPE = " content type";
    private static final String QUERY = "query";
    private static final String OPERATION_NAME = "operationName";
    private static final String VARIABLES = "variables";
    private static final String EXTENSIONS = "extensions";
    private static final String DOCUMENT_ID = "documentId";
    private static final String PERSISTED_QUERY = "persistedQuery";
    private static final String MULTIPART_MIXED = "multipart/mixed";
    private static final String DEFER_SPEC = "deferSpec";
    /**
     * The version of the incremental delivery format that GraphQL Java writes, as Apollo clients name it.
     */
    private static final String DEFER_SPEC_VERSION = "20220824";
    private static final MediaType MULTIPART_MIXED_TYPE = MediaType.of(MULTIPART_MIXED);
    /**
     * The {@code Content-Type} of a response with incremental results: the boundary of the
     * incremental delivery RFC of the GraphQL over HTTP specification, and the version of the format.
     */
    private static final String MULTIPART_MIXED_RESPONSE = MULTIPART_MIXED + "; boundary=\"-\"; " + DEFER_SPEC + "=" + DEFER_SPEC_VERSION;
    /**
     * The delimiter that starts the first part, followed by its headers.
     */
    private static final byte[] FIRST_PART = "\r\n---\r\nContent-Type: application/json; charset=utf-8\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
    /**
     * The headers of a later part, whose delimiter line ended the part before it.
     */
    private static final byte[] NEXT_PART = "Content-Type: application/json; charset=utf-8\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
    /**
     * The delimiter line after a part that another follows.
     */
    private static final byte[] DELIMITER = "\r\n---\r\n".getBytes(StandardCharsets.US_ASCII);
    /**
     * The close delimiter line after the last part.
     */
    private static final byte[] CLOSE_DELIMITER = "\r\n-----\r\n".getBytes(StandardCharsets.US_ASCII);
    private static final String HAS_NEXT = "hasNext";
    private static final Logger LOG = LoggerFactory.getLogger(GraphQLController.class);

    private final GraphQLExecutor executor;
    private final GraphQLJsonSerializer graphQLJsonSerializer;
    private final GraphQLHttpConfiguration httpConfiguration;
    private final GraphQLHttpStatusMapper statusMapper;
    private final GraphQLStreamWriter streamWriter;
    private final ExecutorService blockingExecutor;
    private final ParserOptions parserOptions;
    private final @Nullable Integer maxDocumentLength;
    private final boolean incremental;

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
        this.streamWriter = new GraphQLStreamWriter(graphQLJsonSerializer, executionConfiguration);
        this.blockingExecutor = blockingExecutor;
        ParserOptions parserOptions = DefaultGraphQLExecutor.parserOptions(executionConfiguration);
        this.parserOptions = parserOptions != null ? parserOptions : ParserOptions.getDefaultOperationParserOptions();
        this.maxDocumentLength = executionConfiguration.getLimits().getMaxDocumentLength();
        this.incremental = executionConfiguration.getIncremental().isEnabled();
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
    public CompletionStage<MutableHttpResponse<?>> get(
            @Nullable @QueryValue(QUERY) String query,
            @Nullable @QueryValue(OPERATION_NAME) String operationName,
            @Nullable @QueryValue(VARIABLES) String variables,
            @Nullable @QueryValue(EXTENSIONS) String extensions,
            @Nullable @QueryValue(DOCUMENT_ID) String documentId,
            HttpRequest<?> httpRequest) {
        try {
            MediaType responseType = negotiateWithIncremental(httpRequest);
            if (responseType == null) {
                return CompletableFuture.completedFuture(statusMapper.notAcceptable());
            }
            Map<String, Object> extensionsMap = decodeParameter(EXTENSIONS, extensions);
            String id = emptyToNull(documentId);
            MutableHttpResponse<byte[]> httpResponse = HttpResponse.ok();
            GraphQLRequest request = graphQLRequest(document(query, id, extensionsMap), id, emptyToNull(operationName),
                    decodeParameter(VARIABLES, variables), extensionsMap,
                    GET_OPERATIONS, GraphQLRequest.Transport.HTTP, httpRequest, httpResponse);
            return incrementalResponse(httpRequest, executed -> execute(request, httpResponse, responseType, executed));
        } catch (GraphQLRequestException e) {
            return CompletableFuture.completedFuture(statusMapper.requestError(e.getStatus(), e.getMessage()));
        }
    }

    /**
     * Handles GraphQL {@code POST} requests with an {@code application/json} body, or with an
     * {@code application/graphql} body holding the document. A JSON request whose {@code Accept}
     * header names {@code text/event-stream}, and prefers it to the JSON media types, is answered
     * with a stream of server-sent events, as {@link GraphQLHttpConfiguration.SseConfiguration}
     * describes. One that accepts it as much as the better of the JSON media types gets a stream
     * for a subscription only, and a JSON response for a query or a mutation: the operation that
     * executes decides, the one an interceptor selects included. A request whose
     * {@code Accept} header allows {@code multipart/mixed} receives the results of an operation
     * that defers fragments with {@code @defer} as a {@code multipart/mixed} response, when
     * incremental delivery is enabled.
     *
     * @param query         the GraphQL document, for an {@code application/graphql} request
     * @param operationName the name of the operation to execute, for an {@code application/graphql} request
     * @param variables     the JSON-encoded variables, for an {@code application/graphql} request
     * @param extensions    the JSON-encoded extensions, for an {@code application/graphql} request
     * @param httpRequest   the HTTP request
     * @return the GraphQL response
     */
    @Post(consumes = ALL, produces = {APPLICATION_GRAPHQL_RESPONSE_JSON, APPLICATION_JSON, TEXT_EVENT_STREAM, ALL})
    public CompletionStage<MutableHttpResponse<?>> post(
            @Nullable @QueryValue(QUERY) String query,
            @Nullable @QueryValue(OPERATION_NAME) String operationName,
            @Nullable @QueryValue(VARIABLES) String variables,
            @Nullable @QueryValue(EXTENSIONS) String extensions,
            HttpRequest<?> httpRequest) {
        if (httpConfiguration.getSse().isEnabled()) {
            EventStreamPreference preference;
            try {
                preference = GraphQLStreamWriter.eventStreamPreference(httpRequest);
            } catch (GraphQLRequestException e) {
                return CompletableFuture.completedFuture(statusMapper.requestError(e.getStatus(), e.getMessage()));
            }
            boolean json = APPLICATION_JSON_TYPE.equals(httpRequest.getContentType().orElse(null));
            if (preference == EventStreamPreference.PREFERRED) {
                if (json) {
                    return streamedResponse(httpRequest, executed -> postEventStream(httpRequest, readBody(httpRequest), executed));
                }
                if (!acceptsIncremental(httpRequest)) {
                    return CompletableFuture.completedFuture(statusMapper.requestError(UNSUPPORTED_MEDIA_TYPE,
                            "GraphQL SSE requests must use the " + APPLICATION_JSON + CONTENT_TYPE));
                }
                // a body that no stream of events takes, such as an application/graphql one, is
                // answered as a client that accepts multipart/mixed too is answered without the stream
            }
            if ((preference == EventStreamPreference.EQUAL || preference == EventStreamPreference.ACCEPTED && incremental) && json) {
                // a stream for a subscription, if the client accepts it as much as JSON, or for
                // incremental results, which the operation that executes tells
                return streamedResponse(httpRequest,
                        executed -> postStreamOrResponse(httpRequest, preference == EventStreamPreference.EQUAL, executed));
            }
        }
        return incrementalResponse(httpRequest,
                executed -> postResponse(query, operationName, variables, extensions, httpRequest, executed));
    }

    /**
     * Answers a request whose response may carry the incremental results of an operation that defers
     * fragments, if incremental delivery is enabled. When it is not delivered they are released, as
     * {@link #streamedResponse} releases the events of a subscription.
     *
     * @param httpRequest the HTTP request
     * @param respond     gives the response, and completes the stage it is given, if any, with the
     *                    result of the execution
     */
    private CompletionStage<MutableHttpResponse<?>> incrementalResponse(
            HttpRequest<?> httpRequest,
            Function<@Nullable CompletableFuture<ExecutionResult>, CompletionStage<MutableHttpResponse<?>>> respond) {
        return incremental ? streamedResponse(httpRequest, respond) : cancelWhenAbandoned(httpRequest, respond.apply(null));
    }

    /**
     * Answers a request whose response may stream the events of a subscription, or incremental
     * results. When the response is not delivered, because the client abandoned the request or the
     * response was cancelled, they are released, even if the execution completed meanwhile.
     *
     * @param httpRequest the HTTP request
     * @param post        gives the response, and completes the stage it is given with the result of
     *                    the execution
     */
    private static CompletionStage<MutableHttpResponse<?>> streamedResponse(
            HttpRequest<?> httpRequest, Function<CompletableFuture<ExecutionResult>, CompletionStage<MutableHttpResponse<?>>> post) {
        CompletableFuture<ExecutionResult> executed = new CompletableFuture<>();
        CompletionStage<MutableHttpResponse<?>> response = cancelWhenAbandoned(httpRequest, post.apply(executed));
        response.whenComplete((delivered, error) -> {
            if (error != null) {
                executed.thenAccept(ExecutionResults::discard);
            }
        });
        return response;
    }

    /**
     * Answers a JSON {@code POST} request that accepts {@code text/event-stream}: with a stream of
     * server-sent events if the operation that executes is a subscription, which an interceptor
     * may select, or defers fragments, which the client does not prefer {@code multipart/mixed}
     * for, and otherwise as a request for a JSON response. The request is executed once.
     *
     * @param subscriptions whether the client accepts {@code text/event-stream} as much as the
     *                      JSON media types, so that the request may execute a subscription
     * @param executed      completes with the result of the execution
     */
    private CompletionStage<MutableHttpResponse<?>> postStreamOrResponse(HttpRequest<?> httpRequest, boolean subscriptions,
                                                                         CompletableFuture<ExecutionResult> executed) {
        MediaType responseType;
        try {
            responseType = GraphQLMediaTypeNegotiator.negotiate(httpRequest, httpConfiguration.isLegacyStatusCodes());
        } catch (GraphQLRequestException e) {
            return CompletableFuture.completedFuture(statusMapper.requestError(e.getStatus(), e.getMessage()));
        }
        if (responseType == null) {
            return CompletableFuture.completedFuture(statusMapper.notAcceptable());
        }
        // cancelling the response cancels the reading of the body, or the execution once it has started
        return GraphQLController.<byte[], MutableHttpResponse<?>>composeCancellable(readBody(httpRequest), body -> {
            try {
                // the body is decoded once, here, for both the choice of the response and the execution
                Object json = decodeBody(body);
                return json instanceof Map<?, ?> map
                        ? executeStreamOrResponse(map, httpRequest, subscriptions, responseType, executed)
                        // a batch, or not a request at all: answered as a request for a JSON response
                        : executeJson(json, httpRequest, responseType, null);
            } catch (GraphQLRequestException e) {
                return CompletableFuture.completedFuture(statusMapper.requestError(e, responseType));
            }
        }, null);
    }

    private CompletionStage<MutableHttpResponse<?>> executeStreamOrResponse(Map<?, ?> map, HttpRequest<?> httpRequest, boolean subscriptions,
                                                                            MediaType responseType,
                                                                            CompletableFuture<ExecutionResult> executed) {
        MutableHttpResponse<byte[]> httpResponse = HttpResponse.ok();
        // the transport is a guess, from the document, that an interceptor may prove wrong
        // the incremental results of an operation that defers fragments are delivered as
        // events, if the client does not accept multipart/mixed, whatever the transport
        GraphQLRequest request = fromJson(map, subscriptions ? SSE_OPERATIONS : POST_OPERATIONS,
                subscriptions && isSubscription(map) ? GraphQLRequest.Transport.SSE : GraphQLRequest.Transport.HTTP,
                httpRequest, httpResponse).mutate().incrementalDelivery(true).build();
        CompletionStage<ExecutionResult> execution = executeSafely(request);
        execution.thenAccept(executed::complete);
        CompletableFuture<MutableHttpResponse<?>> response = handleInContext(execution, (result, e) -> {
            if (e != null) {
                return statusMapper.failed(httpResponse, e);
            }
            if (result instanceof IncrementalExecutionResult || result.getData() instanceof Publisher<?>) {
                return stream(httpRequest, request, httpResponse, result);
            }
            return statusMapper.respond(httpResponse, statusMapper.status(result, request, responseType), responseType, result.toSpecification());
        });
        propagateCancellation(response, execution);
        return response;
    }

    /**
     * Answers a client that accepts a stream of events: with that stream, unless the operation
     * defers fragments and the client accepts {@code multipart/mixed}, which carries its results too,
     * at least as much.
     */
    private MutableHttpResponse<?> stream(HttpRequest<?> httpRequest, GraphQLRequest request, MutableHttpResponse<byte[]> httpResponse,
                                          ExecutionResult result) {
        return result instanceof IncrementalExecutionResult && prefersMultipart(httpRequest)
                ? multipart(httpResponse, statusMapper.status(result, request, MULTIPART_MIXED_TYPE), result)
                : eventStream(httpResponse, result);
    }

    /**
     * Whether the decoded body of a JSON request holds a subscription: the operation of its
     * document that its operation name selects is one. The document is parsed under the limits of the execution,
     * its maximum length and the parser options that its maximum number of tokens sets, so that it
     * is parsed here only if the execution would parse it. It only says which transport the
     * request reports to interceptors: the operation that executes decides the response.
     */
    private boolean isSubscription(Map<?, ?> map) {
        // the keyword cannot be escaped, so most documents need no second parse
        if (!(map.get(QUERY) instanceof String document) || !containsTopLevelSubscription(document)
                || maxDocumentLength != null && document.length() > maxDocumentLength) {
            return false;
        }
        String name = map.get(OPERATION_NAME) instanceof String operationName && !operationName.isEmpty() ? operationName : null;
        try {
            OperationDefinition selected = selectedOperation(document, name);
            return selected != null && selected.getOperation() == OperationDefinition.Operation.SUBSCRIPTION;
        } catch (RuntimeException e) {
            // answered as a request for a JSON response
            return false;
        }
    }

    /**
     * Scans for the {@code subscription} operation keyword at brace depth 0 outside strings and
     * comments, avoiding a full GraphQL parse on the event loop when {@code subscription} appears
     * only as a field name, argument, or comment.
     */
    private static boolean containsTopLevelSubscription(String document) {
        if (!document.contains("subscription")) {
            return false;
        }
        int len = document.length();
        int depth = 0;
        for (int i = 0; i < len; ) {
            char c = document.charAt(i);
            if (c == '#') {
                int nl = document.indexOf('\n', i + 1);
                i = nl < 0 ? len : nl + 1;
            } else if (c == '"') {
                if (i + 2 < len && document.charAt(i + 1) == '"' && document.charAt(i + 2) == '"') {
                    i = skipBlockString(document, i + 3);
                } else {
                    i = skipString(document, i + 1);
                }
            } else if (c == '{') {
                depth++;
                i++;
            } else if (c == '}') {
                if (depth > 0) {
                    depth--;
                }
                i++;
            } else if (depth == 0 && c == 's' && matchesKeyword(document, i, "subscription")) {
                return true;
            } else {
                i++;
            }
        }
        return false;
    }

    private static boolean matchesKeyword(String document, int start, String keyword) {
        int end = start + keyword.length();
        if (end > document.length() || !document.regionMatches(start, keyword, 0, keyword.length())) {
            return false;
        }
        boolean startOk = start == 0 || !isNameContinue(document.charAt(start - 1));
        boolean endOk = end == document.length() || !isNameContinue(document.charAt(end));
        return startOk && endOk;
    }

    private static boolean isNameContinue(char c) {
        return c == '_' || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9';
    }

    private static int skipString(String s, int i) {
        int len = s.length();
        while (i < len) {
            char c = s.charAt(i++);
            if (c == '\\') {
                i++;
            } else if (c == '"' || c == '\n' || c == '\r') {
                return i;
            }
        }
        return len;
    }

    private static int skipBlockString(String s, int i) {
        int len = s.length();
        while (i + 2 < len) {
            if (s.charAt(i) == '\\' && i + 3 < len && s.charAt(i + 1) == '"'
                    && s.charAt(i + 2) == '"' && s.charAt(i + 3) == '"') {
                i += 4;
            } else if (s.charAt(i) == '"' && s.charAt(i + 1) == '"' && s.charAt(i + 2) == '"') {
                return i + 3;
            } else {
                i++;
            }
        }
        return len;
    }

    /**
     * @return the operation of the document with the name, or its only one if there is no name, or
     * {@code null} if there is none
     */
    private @Nullable OperationDefinition selectedOperation(String document, @Nullable String name) {
        List<OperationDefinition> operations = Parser.parse(ParserEnvironment.newParserEnvironment()
                        .document(document)
                        .parserOptions(parserOptions)
                        .build())
                .getDefinitionsOfType(OperationDefinition.class);
        if (name == null) {
            return operations.size() == 1 ? operations.getFirst() : null;
        }
        for (OperationDefinition operation : operations) {
            if (name.equals(operation.getName())) {
                return operation;
            }
        }
        return null;
    }

    private CompletionStage<MutableHttpResponse<?>> postResponse(@Nullable String query,
                                                                      @Nullable String operationName,
                                                                      @Nullable String variables,
                                                                      @Nullable String extensions,
                                                                      HttpRequest<?> httpRequest,
                                                                      @Nullable CompletableFuture<ExecutionResult> executed) {
        MediaType responseType;
        try {
            responseType = negotiateWithIncremental(httpRequest);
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
            return CompletableFuture.completedFuture(statusMapper.requestError(UNSUPPORTED_MEDIA_TYPE, httpConfiguration.isLegacyContentTypes()
                    ? "GraphQL POST requests must use the " + APPLICATION_JSON + " or " + MediaType.APPLICATION_GRAPHQL + CONTENT_TYPE
                    : "GraphQL POST requests must use the " + APPLICATION_JSON + CONTENT_TYPE));
        }
        // cancelling the response cancels the reading of the body, or the execution once it has started
        return GraphQLController.<byte[], MutableHttpResponse<?>>composeCancellable(readBody(httpRequest), body -> {
            try {
                if (json) {
                    return executeJson(decodeBody(body), httpRequest, responseType, executed);
                }
                MutableHttpResponse<byte[]> httpResponse = HttpResponse.ok();
                String document = query != null ? query : new String(body, httpRequest.getCharacterEncoding());
                if (query == null && document.isBlank()) {
                    throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "The GraphQL request body is required");
                }
                GraphQLRequest request = graphQLRequest(document, emptyToNull(operationName),
                        decodeParameter(VARIABLES, variables), decodeParameter(EXTENSIONS, extensions),
                        POST_OPERATIONS, httpRequest, httpResponse);
                return execute(request, httpResponse, responseType, executed);
            } catch (GraphQLRequestException e) {
                return CompletableFuture.completedFuture(statusMapper.requestError(e, responseType));
            }
        }, null);
    }

    /**
     * Answers a JSON {@code POST} request that asks for {@code text/event-stream}, following the
     * distinct connections mode of the
     * <a href="https://github.com/enisdenjo/graphql-sse/blob/master/PROTOCOL.md">GraphQL over Server-Sent Events protocol</a>.
     * Each result of the operation is a {@code next} event, one for a query or a mutation and one
     * for each event of a subscription, and a {@code complete} event ends the stream. An operation
     * that defers fragments with {@code @defer} has a {@code next} event for its initial result and
     * one for each incremental payload. A request
     * that cannot be executed, such as one whose document does not validate, is answered as a
     * {@code POST} request that accepts {@code application/graphql-response+json} is.
     */
    private CompletionStage<MutableHttpResponse<?>> postEventStream(HttpRequest<?> httpRequest, CompletionStage<byte[]> readBody,
                                                                    CompletableFuture<ExecutionResult> executed) {
        // cancelling the response cancels the reading of the body, or the execution once it has started
        return GraphQLController.<byte[], MutableHttpResponse<?>>composeCancellable(readBody, body -> {
            MutableHttpResponse<byte[]> httpResponse = HttpResponse.ok();
            GraphQLRequest request;
            try {
                if (!(decodeBody(body) instanceof Map<?, ?> map)) {
                    throw new GraphQLRequestException(BAD_REQUEST, "The GraphQL request body must be a JSON object");
                }
                request = fromJson(map, SSE_OPERATIONS, GraphQLRequest.Transport.SSE, httpRequest, httpResponse);
            } catch (GraphQLRequestException e) {
                return CompletableFuture.completedFuture(statusMapper.requestError(e.getStatus(), e.getMessage()));
            }
            CompletionStage<ExecutionResult> execution = executeSafely(request);
            execution.thenAccept(executed::complete);
            CompletableFuture<MutableHttpResponse<?>> response = handleInContext(execution, (result, e) -> {
                if (e != null) {
                    return statusMapper.failed(httpResponse, e);
                }
                if (!result.isDataPresent() && !result.getErrors().isEmpty()) {
                    // not executed: answered with a status, as a request for a JSON response is
                    return statusMapper.respond(httpResponse,
                            statusMapper.status(result, request, GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON_TYPE),
                            GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON_TYPE, result.toSpecification());
                }
                return stream(httpRequest, request, httpResponse, result);
            });
            propagateCancellation(response, execution);
            return response;
        }, null);
    }

    /**
     * Writes the results of an operation as a {@code multipart/mixed} response, following the
     * <a href="https://github.com/graphql/graphql-over-http/blob/main/rfcs/IncrementalDelivery.md">incremental
     * delivery RFC</a> of the GraphQL over HTTP specification: each result is a part with a JSON
     * body, and the close delimiter ends the response. Each part is sent with the whole delimiter
     * line that follows it, {@code \r\n---\r\n}, or the close delimiter line after the last,
     * {@code \r\n-----\r\n}, as Apollo Server writes them, so that a client, even one that reads
     * line by line, can read a part as soon as it arrives. Each part is encoded in the context that is
     * current now, that of the request, on whatever thread gives its result.
     */
    private MutableHttpResponse<?> multipart(MutableHttpResponse<byte[]> httpResponse, int status, ExecutionResult result) {
        AtomicBoolean first = new AtomicBoolean(true);
        // whether the last part sent was followed by a delimiter that opens another
        AtomicBoolean open = new AtomicBoolean();
        AtomicBoolean closed = new AtomicBoolean();
        PropagatedContext context = PropagatedContext.getOrEmpty();
        Flux<byte[]> parts = GraphQLStreamWriter.results(result)
                // encoded before the errors are handled, so that a result that cannot be written as
                // JSON also ends the stream with an error part and the close delimiter
                .map(part -> StreamErrors.signalled(context,
                        () -> new EncodedPart(graphQLJsonSerializer.serializeToBytes(part), Boolean.TRUE.equals(part.get(HAS_NEXT)))))
                .onErrorResume(e -> Mono.just(StreamErrors.signalled(context, () -> failedPart(e))))
                .map(part -> {
                    open.set(part.hasNext());
                    byte[] tail = part.hasNext() ? DELIMITER : CLOSE_DELIMITER;
                    if (!part.hasNext()) {
                        closed.set(true);
                    }
                    return concat(first.getAndSet(false) ? FIRST_PART : NEXT_PART, part.json(), tail);
                })
                // a stream that ends after a part that announced another is closed with an empty last part
                .concatWith(Mono.fromSupplier(() -> open.get() && closed.compareAndSet(false, true)
                        ? concat(NEXT_PART, StreamErrors.signalled(context, () -> graphQLJsonSerializer.serializeToBytes(Map.of(HAS_NEXT, false))),
                                CLOSE_DELIMITER)
                        : null));
        @SuppressWarnings({"unchecked", "rawtypes"})
        MutableHttpResponse<Object> response = (MutableHttpResponse) GraphQLMediaTypeNegotiator.varyByAccept(
                GraphQLHttpStatusMapper.applyStatus(httpResponse, status));
        response.getHeaders().remove(HttpHeaders.CONTENT_TYPE);
        return response
                .header(HttpHeaders.CONTENT_TYPE, MULTIPART_MIXED_RESPONSE)
                .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                .body(parts);
    }

    private EncodedPart failedPart(Throwable e) {
        LOG.error("Error streaming GraphQL results: {}", e.getMessage(), e);
        Map<String, Object> error = new LinkedHashMap<>(GraphQLHttpStatusMapper.errors(statusMapper.defaultErrorMessage()));
        error.put(HAS_NEXT, false);
        return new EncodedPart(graphQLJsonSerializer.serializeToBytes(error), false);
    }

    private static byte[] concat(byte[] head, byte[] body, byte[] tail) {
        byte[] bytes = new byte[head.length + body.length + tail.length];
        System.arraycopy(head, 0, bytes, 0, head.length);
        System.arraycopy(body, 0, bytes, head.length, body.length);
        System.arraycopy(tail, 0, bytes, head.length + body.length, tail.length);
        return bytes;
    }

    private MutableHttpResponse<?> eventStream(MutableHttpResponse<byte[]> httpResponse, ExecutionResult result) {
        return GraphQLMediaTypeNegotiator.varyByAccept(httpResponse)
                .contentType(MediaType.TEXT_EVENT_STREAM_TYPE)
                .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                .body(streamWriter.events(result, httpConfiguration.getSse().getKeepAlive()));
    }

    private CompletionStage<byte[]> readBody(HttpRequest<?> httpRequest) {
        // a filter may continue with a wrapper of the request received, which is not a server
        // request itself: unless it sets a body, the bytes received are still the body
        ServerHttpRequest<?> serverRequest = setsBody(httpRequest) ? null : serverRequest(httpRequest);
        if (serverRequest != null) {
            // the body is decoded from the buffer it arrived in, without converting it to a String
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
        // the body that a filter set, which replaces the bytes received, or the body of a request
        // that is not a server request
        Object body = httpRequest.getBody().orElse(null);
        try {
            if (body instanceof byte[] data) {
                return CompletableFuture.completedFuture(data);
            }
            if (body instanceof CharSequence text) {
                return CompletableFuture.completedFuture(text.toString().getBytes(httpRequest.getCharacterEncoding()));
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
    public CompletionStage<MutableHttpResponse<?>> postMultipart(@Body MultipartBody body, HttpRequest<?> httpRequest) {
        MediaType responseType;
        try {
            responseType = negotiateWithIncremental(httpRequest);
            if (responseType == null) {
                return CompletableFuture.completedFuture(statusMapper.notAcceptable());
            }
            GraphQLMultipartParser.checkMultipartAccepted(httpRequest, httpConfiguration.getMultipart());
        } catch (GraphQLRequestException e) {
            return CompletableFuture.completedFuture(statusMapper.requestError(e.getStatus(), e.getMessage()));
        }
        return incrementalResponse(httpRequest, executed -> multipartResponse(body, httpRequest, responseType, executed));
    }

    private CompletionStage<MutableHttpResponse<?>> multipartResponse(MultipartBody body, HttpRequest<?> httpRequest, MediaType responseType,
                                                                      @Nullable CompletableFuture<ExecutionResult> executed) {
        // cancelling the response cancels the collection of the parts, an operation that has not
        // started on the blocking executor yet, or the execution once it has started
        CompletableFuture<MutableHttpResponse<?>> execution = GraphQLController.<Map<String, CompletedPart>, MutableHttpResponse<?>>composeCancellable(
                GraphQLMultipartParser.collectParts(body, httpConfiguration.getMultipart().getMaxParts()), parts -> {
            try {
                return executeMultipartRequest(parts, httpRequest, responseType, executed);
            } catch (GraphQLRequestException e) {
                return CompletableFuture.completedFuture(statusMapper.requestError(e, responseType));
            }
        }, blockingExecutor);
        CompletableFuture<MutableHttpResponse<?>> response = handleInContext(execution,
                (r, e) -> e == null ? r : statusMapper.failed(HttpResponse.ok(), e));
        propagateCancellation(response, execution);
        return response;
    }

    /**
     * Cancels the response, and so the reading of the body, or the execution once it has started,
     * when the client abandons the request before the response is written: it closes the HTTP/1.1
     * connection or resets the HTTP/2 stream. Micronaut adapts the stage that a route returns into a
     * stage of its own, which it does not cancel the stage of the route through.
     *
     * <p>The route then ends as Micronaut ends a request whose client went away, with a closed
     * channel, which it does not log as an error, and not with the cancellation, which it would
     * log as an unexpected error of the application for each client that disconnects.</p>
     *
     * @param httpRequest the HTTP request
     * @param response    the response
     * @param <T>         the type of the response
     * @return the response of the route
     */
    private static <T> CompletionStage<T> cancelWhenAbandoned(HttpRequest<?> httpRequest, CompletionStage<T> response) {
        if (!(response instanceof CompletableFuture<T> future) || future.isDone()) {
            return response;
        }
        ServerHttpRequest<?> serverRequest = serverRequest(httpRequest);
        if (serverRequest == null) {
            return response;
        }
        CompletableFuture<T> answer = new CompletableFuture<>();
        // runs on the event loop of the connection: cancelling only signals the stages in progress
        Runnable remove = serverRequest.whenAbandoned(() -> {
            answer.completeExceptionally(new ClosedChannelException());
            future.cancel(false);
        });
        if (remove == null) {
            return response;
        }
        future.whenComplete((value, error) -> {
            if (error != null) {
                answer.completeExceptionally(error);
            } else {
                answer.complete(value);
            }
        });
        answer.whenComplete((value, error) -> {
            remove.run();
            if (answer.isCancelled()) {
                // whoever cancels the response of the route cancels the response
                future.cancel(false);
            }
        });
        return answer;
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

    private @Nullable Object decodeBody(byte[] body) {
        try {
            return graphQLJsonSerializer.deserialize(body, Object.class);
        } catch (RuntimeException e) {
            throw new GraphQLRequestException(BAD_REQUEST, "Invalid JSON in GraphQL request body");
        }
    }

    /**
     * Executes the decoded body of a JSON request: a batch, if batching is enabled, or a single request.
     *
     * @param executed completes with the result of a single request, if given
     */
    private CompletionStage<MutableHttpResponse<?>> executeJson(@Nullable Object json, HttpRequest<?> httpRequest, MediaType responseType,
                                                                @Nullable CompletableFuture<ExecutionResult> executed) {
        if (json instanceof List<?> batch) {
            return executeBatch(batch, httpRequest, responseType);
        }
        if (!(json instanceof Map<?, ?> map)) {
            throw new GraphQLRequestException(BAD_REQUEST, "The GraphQL request body must be a JSON object");
        }
        MutableHttpResponse<byte[]> httpResponse = HttpResponse.ok();
        return execute(fromJson(map, httpRequest, httpResponse), httpResponse, responseType, executed);
    }

    private CompletableFuture<MutableHttpResponse<?>> execute(GraphQLRequest request,
                                                              MutableHttpResponse<byte[]> httpResponse,
                                                              MediaType responseType,
                                                              @Nullable CompletableFuture<ExecutionResult> executed) {
        CompletionStage<ExecutionResult> stage = executeSafely(request);
        if (executed != null) {
            stage.thenAccept(executed::complete);
        }
        CompletableFuture<MutableHttpResponse<?>> response = handleInContext(stage, (result, e) -> {
            if (e != null) {
                return statusMapper.failed(httpResponse, e);
            }
            if (result instanceof IncrementalExecutionResult
                    || MULTIPART_MIXED_TYPE.equals(responseType) && result.isDataPresent()) {
                // a result with data: a success, or a partial success with the configured status,
                // whatever the client would have got as JSON, since the response is multipart/mixed
                return multipart(httpResponse, statusMapper.status(result, request, MULTIPART_MIXED_TYPE), result);
            }
            int status = statusMapper.status(result, request, responseType);
            if (status == HttpStatus.METHOD_NOT_ALLOWED.getCode()) {
                httpResponse.header(HttpHeaders.ALLOW, HttpMethod.POST.name());
            }
            statusMapper.noStoreForMissingDocument(httpResponse, result, request);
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

    private CompletionStage<MutableHttpResponse<?>> executeBatch(List<?> batch, HttpRequest<?> httpRequest, MediaType responseType) {
        GraphQLHttpConfiguration.BatchingConfiguration batching = httpConfiguration.getBatching();
        if (!batching.isEnabled()) {
            throw new GraphQLRequestException(BAD_REQUEST, "Batched GraphQL requests are not enabled");
        }
        if (MULTIPART_MIXED_TYPE.equals(responseType)) {
            // the results of a batch are a JSON array, which the client does not accept
            throw new GraphQLRequestException(HttpStatus.NOT_ACCEPTABLE, "The response to a batched request can only be "
                    + APPLICATION_GRAPHQL_RESPONSE_JSON + " or " + APPLICATION_JSON);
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
        CompletableFuture<MutableHttpResponse<?>> response = handleInContext(chain, (ignored, e) -> {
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
            // the results of a batch are written together, so none is delivered incrementally
            GraphQLRequest request = fromJson(map, httpRequest, httpResponse).mutate().incrementalDelivery(false).build();
            CompletionStage<ExecutionResult> execution = executeSafely(request);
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
                Throwable cause = StreamErrors.unwrap(e);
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

    private CompletionStage<MutableHttpResponse<?>> executeMultipartRequest(Map<String, CompletedPart> parts,
                                                                                 HttpRequest<?> httpRequest,
                                                                                 MediaType responseType,
                                                                                 @Nullable CompletableFuture<ExecutionResult> executed) {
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
        Map<String, Object> extensions = objectParameter(EXTENSIONS, operationsMap.get(EXTENSIONS));
        String documentId = emptyToNull(stringParameter(DOCUMENT_ID, operationsMap.get(DOCUMENT_ID)));
        String query = document(operationsMap.get(QUERY), documentId, extensions);
        Map<String, @Nullable Object> variables = objectParameter(VARIABLES, operationsMap.get(VARIABLES));
        Map<String, @Nullable Object> requestVariables = variables == null ? new LinkedHashMap<>() : new LinkedHashMap<>(variables);
        Map<String, Object> multipartMapping = decodeObject("map",
                GraphQLMultipartParser.partToBytes(GraphQLMultipartParser.getRequiredPart(parts, "map")));
        GraphQLMultipartParser.applyMapping(multipartMapping, parts, requestVariables);
        MutableHttpResponse<byte[]> httpResponse = HttpResponse.ok();
        GraphQLRequest request = graphQLRequest(query, documentId,
                stringParameter(OPERATION_NAME, operationsMap.get(OPERATION_NAME)),
                requestVariables, extensions,
                POST_OPERATIONS, GraphQLRequest.Transport.HTTP, httpRequest, httpResponse);
        return execute(request, httpResponse, responseType, executed);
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
                                                 @Nullable Map<String, @Nullable Object> variables,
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
                // server-sent events carry incremental payloads, and HTTP a multipart/mixed response
                .incrementalDelivery(transport == GraphQLRequest.Transport.SSE || acceptsIncremental(httpRequest))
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

    /**
     * Picks the response media type as {@link GraphQLMediaTypeNegotiator#negotiate(HttpRequest)}
     * does, or {@code multipart/mixed} for a client that accepts neither JSON media type but
     * accepts incremental results.
     */
    private @Nullable MediaType negotiateWithIncremental(HttpRequest<?> httpRequest) {
        MediaType responseType = GraphQLMediaTypeNegotiator.negotiate(httpRequest, httpConfiguration.isLegacyStatusCodes());
        return responseType == null && acceptsIncremental(httpRequest) ? MULTIPART_MIXED_TYPE : responseType;
    }

    /**
     * Whether the client accepts incremental results: its {@code Accept} header names
     * {@code multipart/mixed} itself, not through a wildcard, either without a version of the
     * format or with {@code deferSpec=20220824}, the format GraphQL Java writes, as Apollo and
     * other clients send it.
     */
    private static boolean acceptsIncremental(HttpRequest<?> httpRequest) {
        return incrementalQuality(httpRequest).signum() > 0;
    }

    /**
     * Whether the incremental results of an operation are sent as {@code multipart/mixed} rather
     * than as server-sent events: the client accepts the first at least as much as the second.
     */
    private static boolean prefersMultipart(HttpRequest<?> httpRequest) {
        BigDecimal multipart = incrementalQuality(httpRequest);
        return multipart.signum() > 0 && multipart.compareTo(GraphQLStreamWriter.eventStreamQuality(httpRequest)) >= 0;
    }

    /**
     * @return the quality that the {@code Accept} header gives the {@code multipart/mixed} format
     * that GraphQL Java writes: that of the most specific range that matches the response, whose
     * parameters other than its quality are all those of the response, with their values, such as
     * {@code deferSpec=20220824}, or zero
     */
    private static BigDecimal incrementalQuality(HttpRequest<?> httpRequest) {
        Collection<MediaType> accept;
        try {
            accept = httpRequest.accept();
        } catch (IllegalArgumentException _) {
            throw new GraphQLRequestException(BAD_REQUEST, "Invalid Accept header");
        }
        BigDecimal quality = BigDecimal.ZERO;
        int specificity = -1;
        for (MediaType range : accept) {
            if (!range.getName().equalsIgnoreCase(MULTIPART_MIXED)) {
                continue;
            }
            int matched = matchedParameters(range);
            if (matched < 0) {
                // a range for another boundary or version of the format says nothing of this one
                continue;
            }
            BigDecimal rangeQuality = GraphQLMediaTypeNegotiator.parseQuality(range);
            if (matched > specificity) {
                specificity = matched;
                quality = rangeQuality;
            } else if (matched == specificity) {
                quality = quality.max(rangeQuality);
            }
        }
        // a client that names the version, as with q=0 to refuse it, says how much it accepts it
        return quality;
    }

    /**
     * @return how many parameters of a {@code multipart/mixed} range, besides its quality, the
     * response has with their values, or -1 if it does not have one of them
     */
    private static int matchedParameters(MediaType range) {
        int matched = 0;
        OptionalValues<String> parameters = range.getParameters();
        for (CharSequence key : parameters) {
            String name = key.toString();
            if (name.equalsIgnoreCase("q")) {
                continue;
            }
            String value = parameter(range, name);
            boolean matches = name.equalsIgnoreCase(DEFER_SPEC) && DEFER_SPEC_VERSION.equals(value)
                    || name.equalsIgnoreCase("boundary") && "-".equals(value);
            if (!matches) {
                return -1;
            }
            matched++;
        }
        return matched;
    }

    private static @Nullable String parameter(MediaType mediaType, String name) {
        OptionalValues<String> parameters = mediaType.getParameters();
        for (CharSequence key : parameters) {
            String value = key.toString().equalsIgnoreCase(name) ? parameters.get(key).orElse(null) : null;
            if (value != null) {
                return value.length() > 1 && value.startsWith("\"") && value.endsWith("\"") ? value.substring(1, value.length() - 1) : value;
            }
        }
        return null;
    }

    /**
     * The JSON body of a part of a multipart response.
     *
     * @param json    the JSON
     * @param hasNext whether another part follows
     */
    @SuppressWarnings("java:S6218") // parts are written, and never compared
    private record EncodedPart(byte[] json, boolean hasNext) {
    }
}
