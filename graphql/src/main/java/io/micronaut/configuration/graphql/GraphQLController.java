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
package io.micronaut.configuration.graphql;

import graphql.ExecutionResult;
import graphql.language.Document;
import graphql.language.OperationDefinition;
import graphql.parser.InvalidSyntaxException;
import graphql.parser.Parser;
import graphql.parser.ParserEnvironment;
import graphql.parser.ParserOptions;
import jakarta.inject.Inject;
import org.jspecify.annotations.Nullable;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.http.multipart.CompletedFileUpload;
import io.micronaut.http.multipart.CompletedPart;
import io.micronaut.http.server.multipart.MultipartBody;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.core.async.publisher.Publishers;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

import static io.micronaut.http.HttpStatus.BAD_REQUEST;
import static io.micronaut.http.HttpStatus.METHOD_NOT_ALLOWED;
import static io.micronaut.http.HttpStatus.UNPROCESSABLE_ENTITY;
import static io.micronaut.http.HttpStatus.UNSUPPORTED_MEDIA_TYPE;
import static io.micronaut.http.MediaType.ALL;
import static io.micronaut.http.MediaType.APPLICATION_GRAPHQL_TYPE;
import static io.micronaut.http.MediaType.APPLICATION_JSON;
import static io.micronaut.http.MediaType.APPLICATION_JSON_TYPE;
import static io.micronaut.http.MediaType.MULTIPART_FORM_DATA;

/**
 * The GraphQL controller handling GraphQL requests.
 *
 * @author Marcel Overdijk
 * @author James Kleeh
 * @author Alexey Zhokhov
 * @since 1.0
 */
@Controller("${" + GraphQLConfiguration.PATH_CONFIG + ":" + GraphQLConfiguration.DEFAULT_PATH + "}")
public class GraphQLController {

    private final GraphQLInvocation graphQLInvocation;
    private final GraphQLExecutionResultHandler graphQLExecutionResultHandler;
    private final GraphQLJsonSerializer graphQLJsonSerializer;
    private final GraphQLHttpConfiguration httpConfiguration;

    /**
     * Default constructor.
     *
     * @param graphQLInvocation             the {@link GraphQLInvocation} instance
     * @param graphQLExecutionResultHandler the {@link GraphQLExecutionResultHandler} instance
     * @param graphQLJsonSerializer         the {@link GraphQLJsonSerializer} instance
     * @param httpConfiguration             the {@link GraphQLHttpConfiguration} instance
     * @since 5.2.0
     */
    @Inject
    public GraphQLController(
            GraphQLInvocation graphQLInvocation,
            GraphQLExecutionResultHandler graphQLExecutionResultHandler,
            GraphQLJsonSerializer graphQLJsonSerializer,
            GraphQLHttpConfiguration httpConfiguration) {
        this.graphQLInvocation = graphQLInvocation;
        this.graphQLExecutionResultHandler = graphQLExecutionResultHandler;
        this.graphQLJsonSerializer = graphQLJsonSerializer;
        this.httpConfiguration = httpConfiguration;
    }

    /**
     * Constructor that uses the default {@link GraphQLHttpConfiguration}.
     *
     * @param graphQLInvocation             the {@link GraphQLInvocation} instance
     * @param graphQLExecutionResultHandler the {@link GraphQLExecutionResultHandler} instance
     * @param graphQLJsonSerializer         the {@link GraphQLJsonSerializer} instance
     * @deprecated Use {@link #GraphQLController(GraphQLInvocation, GraphQLExecutionResultHandler, GraphQLJsonSerializer, GraphQLHttpConfiguration)} instead.
     */
    @Deprecated(since = "5.2.0", forRemoval = true)
    public GraphQLController(
            GraphQLInvocation graphQLInvocation,
            GraphQLExecutionResultHandler graphQLExecutionResultHandler,
            GraphQLJsonSerializer graphQLJsonSerializer) {
        this(graphQLInvocation, graphQLExecutionResultHandler, graphQLJsonSerializer, new GraphQLHttpConfiguration());
    }

    /**
     * Handles GraphQL {@code GET} requests.
     *
     * @param query         the GraphQL query
     * @param operationName the GraphQL operation name
     * @param variables     the GraphQL variables
     * @param httpRequest   the HTTP request
     * @return the GraphQL response
     */
    @Get(produces = {APPLICATION_JSON, ALL}, single = true)
    public Publisher<MutableHttpResponse<String>> get(
            @QueryValue("query") String query,
            @Nullable @QueryValue("operationName") String operationName,
            @Nullable @QueryValue("variables") String variables,
            HttpRequest httpRequest) {

        // https://graphql.org/learn/serving-over-http/#get-request
        //
        // When receiving an HTTP GET request, the GraphQL query should be specified in the "query" query string.
        // For example, if we wanted to execute the following GraphQL query:
        //
        // {
        //   me {
        //     name
        //   }
        // }
        //
        // This request could be sent via an HTTP GET like so:
        //
        // http://myapi/graphql?query={me{name}}
        //
        // Query variables can be sent as a JSON-encoded string in an additional query parameter called "variables".
        // If the query contains several named operations,
        // an "operationName" query parameter can be used to control which one should be executed.
        //
        // The GraphQL over HTTP specification forbids executing mutations over GET: a GET must
        // be safe, and browsers send it cross-origin, with cookies, without a CORS preflight.

        Map<String, Object> variablesMap = convertVariablesJson(variables);
        Document document;
        try {
            document = Parser.parse(ParserEnvironment.newParserEnvironment()
                    .document(query)
                    .parserOptions(ParserOptions.getDefaultOperationParserOptions())
                    .build());
        } catch (InvalidSyntaxException e) {
            // The operation cannot be known, so the document is not executed. The syntax error is
            // reported as GraphQL Java reports it.
            return syntaxError(e);
        }
        if (!isQueryOnly(document, operationName)) {
            return Publishers.just(methodNotAllowed());
        }
        return executeRequest(query, operationName, variablesMap, httpRequest);
    }

    /**
     * Handles GraphQL {@code POST} multipart requests.
     *
     * @param body        the multipart request body
     * @param httpRequest the HTTP request
     * @return the GraphQL response
     */
    @ExecuteOn(TaskExecutors.BLOCKING)
    @Post(consumes = MULTIPART_FORM_DATA, produces = APPLICATION_JSON, single = true)
    public Publisher<MutableHttpResponse<String>> postMultipart(@Body MultipartBody body, HttpRequest<?> httpRequest) {
        GraphQLHttpConfiguration.MultipartConfiguration multipartConfiguration = httpConfiguration.getMultipart();
        if (!multipartConfiguration.isEnabled()) {
            throw new HttpStatusException(UNSUPPORTED_MEDIA_TYPE, "GraphQL multipart requests are not enabled");
        }
        if (multipartConfiguration.isRequirePreflightHeader() && !hasPreflightHeader(httpRequest, multipartConfiguration)) {
            // multipart/form-data is a content type that a browser sends cross-origin without a
            // CORS preflight, so a page on another origin could otherwise submit a mutation with
            // the user's cookies. A browser only sends a custom header after a preflight.
            throw new HttpStatusException(BAD_REQUEST, "GraphQL multipart requests must include a non-empty "
                    + String.join(", ", multipartConfiguration.getPreflightHeaders()) + " header");
        }
        return Flux.from(body)
                .collectMap(CompletedPart::getName, Function.<CompletedPart>identity())
                .flatMapMany(parts -> {
                    String operationsJson = partToString(getRequiredPart(parts, "operations"));
                    GraphQLRequestBody requestBody;
                    try {
                        requestBody = graphQLJsonSerializer.deserialize(operationsJson, GraphQLRequestBody.class);
                    } catch (RuntimeException _) {
                        throw new HttpStatusException(BAD_REQUEST, "Invalid JSON in GraphQL request body");
                    }
                    String requestQuery = requestBody.getQuery();
                    if (requestQuery == null) {
                        requestQuery = "";
                        requestBody.setQuery(requestQuery);
                    }
                    Map<String, Object> requestVariables = requestBody.getVariables();
                    if (requestVariables == null) {
                        requestVariables = new LinkedHashMap<>();
                        requestBody.setVariables(requestVariables);
                    }
                    Map<String, Object> multipartMapping = convertVariablesJson(partToString(getRequiredPart(parts, "map")));
                    for (Map.Entry<String, Object> entry : multipartMapping.entrySet()) {
                        CompletedPart rawPart = getRequiredPart(parts, entry.getKey());
                        if (!(rawPart instanceof CompletedFileUpload uploadedPart)) {
                            throw new HttpStatusException(UNPROCESSABLE_ENTITY, "Multipart field is not a file upload: " + entry.getKey());
                        }
                        for (String variablePath : asVariablePaths(entry.getValue())) {
                            injectMultipartVariable(requestVariables, variablePath, uploadedPart);
                        }
                    }
                    return Flux.from(executeRequest(
                            requestQuery,
                            requestBody.getOperationName(),
                            requestVariables,
                            httpRequest
                    ));
                });
    }

    /**
     * Handles GraphQL {@code POST} requests.
     *
     * @param query         the GraphQL query
     * @param operationName the GraphQL operation name
     * @param variables     the GraphQL variables
     * @param body          the GraphQL request body
     * @param httpRequest   the HTTP request
     * @return the GraphQL response
     */
    @Post(consumes = ALL, produces = {APPLICATION_JSON, ALL}, single = true)
    public Publisher<MutableHttpResponse<String>> post(
            @Nullable @QueryValue("query") String query,
            @Nullable @QueryValue("operationName") String operationName,
            @Nullable @QueryValue("variables") String variables,
            @Nullable @Body String body,
            HttpRequest httpRequest) {

        Optional<MediaType> contentType = httpRequest.getContentType();

        if (body == null) {
            body = "";
        }

        // https://graphql.org/learn/serving-over-http/#post-request
        //
        // A standard GraphQL POST request should use the application/json content type,
        // and include a JSON-encoded body of the following form:
        //
        // {
        //   "query": "...",
        //   "operationName": "...",
        //   "variables": { "myVariable": "someValue", ... }
        // }

        if (contentType.filter(APPLICATION_JSON_TYPE::equals).isPresent()) {
            if (body.trim().startsWith("[")) {
                GraphQLHttpConfiguration.BatchingConfiguration batching = httpConfiguration.getBatching();
                if (!batching.isEnabled()) {
                    throw new HttpStatusException(BAD_REQUEST, "Batched GraphQL requests are not enabled");
                }
                GraphQLRequestBody[] requests;
                try {
                    requests = graphQLJsonSerializer.deserialize(body, GraphQLRequestBody[].class);
                } catch (RuntimeException e) {
                    throw new HttpStatusException(BAD_REQUEST, "Invalid JSON in GraphQL request body");
                }
                if (requests.length > batching.getMaxSize()) {
                    throw new HttpStatusException(BAD_REQUEST, "Batched GraphQL request has " + requests.length
                            + " operations, more than the maximum of " + batching.getMaxSize());
                }
                return executeBatchRequests(requests, httpRequest);
            }

            GraphQLRequestBody request;
            try {
                request = graphQLJsonSerializer.deserialize(body, GraphQLRequestBody.class);
            } catch (RuntimeException e) {
                throw new HttpStatusException(BAD_REQUEST, "Invalid JSON in GraphQL request body");
            }
            String requestQuery = request.getQuery();
            if (requestQuery == null) {
                requestQuery = "";
            }
            return executeRequest(requestQuery, request.getOperationName(), request.getVariables(), httpRequest);
        }

        // Any other request needs the "application/graphql" Content-Type. Without it, the request
        // could be one that a browser sends cross-origin, with cookies, without a CORS preflight:
        // a form post, a text/plain body, or a POST with no body at all.

        if (contentType.filter(APPLICATION_GRAPHQL_TYPE::equals).isEmpty()) {
            throw new HttpStatusException(UNSUPPORTED_MEDIA_TYPE, "GraphQL POST requests must use the "
                    + APPLICATION_JSON + " or " + MediaType.APPLICATION_GRAPHQL + " content type");
        }

        // In addition to the above, we recommend supporting two additional cases:
        //
        // * If the "query" query string parameter is present (as in the GET example above),
        //   it should be parsed and handled in the same way as the HTTP GET case.

        if (query != null) {
            return executeRequest(query, operationName, convertVariablesJson(variables), httpRequest);
        }

        // * If the "application/graphql" Content-Type header is present,
        //   treat the HTTP POST body contents as the GraphQL query string.

        return executeRequest(body, null, null, httpRequest);
    }

    /**
     * Whether a GET request can only execute a query operation. This fails closed: unless the
     * document holds only queries, the operation the request selects must be found without doubt,
     * so a document that GraphQL Java could resolve to a mutation or subscription is never
     * executed.
     *
     * @param document      the parsed GraphQL document
     * @param operationName the requested operation name
     * @return whether the request executes a query, or fails without executing anything
     */
    private static boolean isQueryOnly(Document document, @Nullable String operationName) {
        List<OperationDefinition> operations = document.getDefinitionsOfType(OperationDefinition.class);
        if (operations.stream().allMatch(operation -> operation.getOperation() == OperationDefinition.Operation.QUERY)) {
            // whatever is selected is a query, or execution fails
            return true;
        }
        List<OperationDefinition> selected;
        if (operationName == null) {
            selected = operations;
        } else {
            selected = operations.stream()
                    .filter(operation -> operationName.equals(operation.getName()))
                    .toList();
        }
        return selected.size() == 1 && selected.getFirst().getOperation() == OperationDefinition.Operation.QUERY;
    }

    private Publisher<MutableHttpResponse<String>> syntaxError(InvalidSyntaxException e) {
        ExecutionResult executionResult = ExecutionResult.newExecutionResult()
                .addError(e.toInvalidSyntaxError())
                .build();
        MutableHttpResponse<String> httpResponse = HttpResponse.status(HttpStatus.OK);
        return Publishers.map(graphQLExecutionResultHandler.handleExecutionResult(Publishers.just(executionResult)),
                graphQLResponseBody -> httpResponse.body(graphQLJsonSerializer.serialize(graphQLResponseBody)));
    }

    private MutableHttpResponse<String> methodNotAllowed() {
        String message = "Only query operations can be executed over GET, use POST to execute a mutation or subscription";
        return HttpResponse.<String>status(METHOD_NOT_ALLOWED)
                .header(HttpHeaders.ALLOW, HttpMethod.POST.name())
                .contentType(MediaType.APPLICATION_JSON_TYPE)
                .body(graphQLJsonSerializer.serialize(Map.of("errors", List.of(Map.of("message", message)))));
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

    private Map<String, Object> convertVariablesJson(@Nullable String jsonMap) {
        if (jsonMap == null) {
            return Collections.emptyMap();
        }
        try {
            return graphQLJsonSerializer.deserialize(jsonMap, Map.class);
        } catch (RuntimeException e) {
            throw new HttpStatusException(BAD_REQUEST, "Invalid JSON in GraphQL variables");
        }
    }

    private Publisher<MutableHttpResponse<String>> executeBatchRequests(GraphQLRequestBody[] requests, HttpRequest httpRequest) {
        MutableHttpResponse<String> batchHttpResponse = HttpResponse.status(HttpStatus.OK);
        List<GraphQLRequestBody> batchRequests = requests == null ? Collections.emptyList() : Arrays.asList(requests);
        return Flux.fromIterable(batchRequests)
                .concatMap(request -> {
                    GraphQLRequestBody batchRequest = Objects.requireNonNullElseGet(request, GraphQLRequestBody::new);
                    String query = batchRequest.getQuery() == null ? "" : batchRequest.getQuery();
                    MutableHttpResponse<String> operationHttpResponse = HttpResponse.status(HttpStatus.OK);
                    return Flux.from(executeGraphQLRequest(query, batchRequest.getOperationName(), batchRequest.getVariables(), httpRequest, operationHttpResponse));
                })
                .collectList()
                .map(graphQLResponseBodies -> batchHttpResponse.body(graphQLJsonSerializer.serialize(graphQLResponseBodies)));
    }

    private CompletedPart getRequiredPart(Map<String, CompletedPart> parts, String name) {
        CompletedPart part = parts.get(name);
        if (part == null) {
            throw new HttpStatusException(UNPROCESSABLE_ENTITY, "Missing multipart field: " + name);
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
                throw new HttpStatusException(UNPROCESSABLE_ENTITY, "Invalid multipart mapping payload");
            }
            return variablePaths;
        }
        throw new HttpStatusException(UNPROCESSABLE_ENTITY, "Invalid multipart mapping payload");
    }

    @SuppressWarnings("unchecked")
    private void injectMultipartVariable(Map<String, Object> variables, String variablePath, CompletedPart part) {
        String[] pathSegments = variablePath.split("\\.");
        if (pathSegments.length < 2 || !"variables".equals(pathSegments[0])) {
            throw new HttpStatusException(UNPROCESSABLE_ENTITY, "Unsupported multipart variable path: " + variablePath);
        }

        Object current = variables;
        for (int i = 1; i < pathSegments.length - 1; i++) {
            String segment = pathSegments[i];
            if (current instanceof Map<?, ?> currentMap) {
                if (!currentMap.containsKey(segment)) {
                    throw new HttpStatusException(UNPROCESSABLE_ENTITY, "Unknown multipart variable path: " + variablePath);
                }
                current = ((Map<String, Object>) currentMap).get(segment);
            } else if (current instanceof List<?> currentList) {
                current = currentList.get(parsePathIndex(segment, currentList.size(), variablePath));
            } else {
                throw new HttpStatusException(UNPROCESSABLE_ENTITY, "Unknown multipart variable path: " + variablePath);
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
        throw new HttpStatusException(UNPROCESSABLE_ENTITY, "Unknown multipart variable path: " + variablePath);
    }

    private void replaceMultipartMapLeaf(Map<String, Object> currentMap, String leafSegment, String variablePath, CompletedPart part) {
        Object existing = currentMap.get(leafSegment);
        if (existing != null || !currentMap.containsKey(leafSegment)) {
            throw new HttpStatusException(UNPROCESSABLE_ENTITY, "Invalid multipart variable path: " + variablePath);
        }
        currentMap.put(leafSegment, part);
    }

    private void replaceMultipartListLeaf(List<Object> currentList, String leafSegment, String variablePath, CompletedPart part) {
        int index = parsePathIndex(leafSegment, currentList.size(), variablePath);
        if (currentList.get(index) != null) {
            throw new HttpStatusException(UNPROCESSABLE_ENTITY, "Invalid multipart variable path: " + variablePath);
        }
        currentList.set(index, part);
    }

    private int parsePathIndex(String segment, int size, String variablePath) {
        try {
            int index = Integer.parseInt(segment);
            if (index < 0 || index >= size) {
                throw new HttpStatusException(UNPROCESSABLE_ENTITY, "Unknown multipart variable path: " + variablePath);
            }
            return index;
        } catch (NumberFormatException _) {
            throw new HttpStatusException(UNPROCESSABLE_ENTITY, "Unknown multipart variable path: " + variablePath);
        }
    }

    private String partToString(CompletedPart part) {
        try {
            return new String(part.getBytes(), StandardCharsets.UTF_8);
        } catch (IOException _) {
            throw new HttpStatusException(UNPROCESSABLE_ENTITY, "Could not process multipart field: " + part.getName());
        }
    }

    /**
     * Executes the GraphQL request and returns the serialized {@link GraphQLResponseBody}.
     *
     * @param query         the GraphQL query
     * @param operationName the GraphQL operation name
     * @param variables     the GraphQL variables
     * @param httpRequest   the HTTP request
     * @return the serialized GraphQL response
     */
    private Publisher<MutableHttpResponse<String>> executeRequest(
            String query,
            @Nullable String operationName,
            @Nullable Map<String, Object> variables,
            HttpRequest httpRequest) {
        MutableHttpResponse<String> httpResponse = HttpResponse.status(HttpStatus.OK);
        Publisher<GraphQLResponseBody> responseBody = executeGraphQLRequest(query, operationName, variables, httpRequest, httpResponse);
        return Publishers.map(responseBody, graphQLResponseBody -> httpResponse.body(graphQLJsonSerializer.serialize(graphQLResponseBody)));
    }

    private Publisher<GraphQLResponseBody> executeGraphQLRequest(
            String query,
            @Nullable String operationName,
            @Nullable Map<String, Object> variables,
            HttpRequest httpRequest,
            MutableHttpResponse<String> httpResponse) {
        GraphQLInvocationData invocationData = new GraphQLInvocationData(query, operationName, variables);
        // create empty response entity first and pass it to GraphQLInvocation
        Publisher<ExecutionResult> executionResult = graphQLInvocation.invoke(invocationData, httpRequest, httpResponse);
        return graphQLExecutionResultHandler.handleExecutionResult(executionResult);
    }
}

