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
import io.micronaut.core.annotation.Internal;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.exceptions.HttpStatusException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;

import static io.micronaut.graphql.GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON;
import static io.micronaut.graphql.GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON_UTF8;
import static io.micronaut.graphql.GraphQLMediaType.APPLICATION_JSON_UTF8;
import static io.micronaut.http.HttpStatus.BAD_REQUEST;
import static io.micronaut.http.HttpStatus.UNPROCESSABLE_ENTITY;
import static io.micronaut.http.MediaType.APPLICATION_JSON;
import static io.micronaut.http.MediaType.APPLICATION_JSON_TYPE;

/**
 * Maps GraphQL execution results and errors to GraphQL-over-HTTP status codes and responses.
 *
 * @since 6.0.0
 */
@Internal
final class GraphQLHttpStatusMapper {

    static final int PARTIAL_SUCCESS = 294;
    private static final Logger LOG = LoggerFactory.getLogger(GraphQLHttpStatusMapper.class);
    private static final int MIN_SUCCESS = 200;
    private static final int MAX_SUCCESS = 299;

    private final GraphQLJsonSerializer graphQLJsonSerializer;
    private final GraphQLHttpConfiguration httpConfiguration;
    private final GraphQLExecutionConfiguration executionConfiguration;

    GraphQLHttpStatusMapper(GraphQLJsonSerializer graphQLJsonSerializer,
                            GraphQLHttpConfiguration httpConfiguration,
                            GraphQLExecutionConfiguration executionConfiguration) {
        this.graphQLJsonSerializer = graphQLJsonSerializer;
        this.httpConfiguration = httpConfiguration;
        this.executionConfiguration = executionConfiguration;
    }

    int status(ExecutionResult result, GraphQLRequest request, MediaType responseType) {
        if (!result.isDataPresent() && isGet(request) && hasError(result, GraphQLErrorType.OPERATION_NOT_ALLOWED)) {
            // the method is wrong for the operation, which legacy status codes do not hide
            return HttpStatus.METHOD_NOT_ALLOWED.getCode();
        }
        if (!result.isDataPresent() && hasError(result, GraphQLErrorType.INCREMENTAL_DELIVERY_NOT_ACCEPTED)) {
            // the operation defers fragments, which the client does not accept multipart/mixed for
            return HttpStatus.NOT_ACCEPTABLE.getCode();
        }
        if (isLegacy(responseType)) {
            return HttpStatus.OK.getCode();
        }
        if (result.isDataPresent()) {
            return result.getErrors().isEmpty() ? HttpStatus.OK.getCode() : httpConfiguration.getPartialSuccessStatus();
        }
        for (GraphQLError error : result.getErrors()) {
            Integer status = status(error.getErrorType());
            if (status != null) {
                return status;
            }
        }
        // validation, an operation that cannot be determined, variables that cannot be coerced, a limit
        return UNPROCESSABLE_ENTITY.getCode();
    }

    /**
     * @return the status that an error of the classification gives a response without data, or
     * {@code null} if the next error, if any, decides
     */
    private @Nullable Integer status(@Nullable ErrorClassification classification) {
        if (classification == ErrorType.InvalidSyntax || classification == GraphQLErrorType.BAD_REQUEST) {
            return BAD_REQUEST.getCode();
        }
        if (classification == GraphQLErrorType.OPERATION_NOT_ALLOWED) {
            return UNPROCESSABLE_ENTITY.getCode();
        }
        if (classification == GraphQLErrorType.TIMEOUT) {
            return httpConfiguration.getExecutionTimeoutStatus();
        }
        return classification == GraphQLErrorType.UNAVAILABLE ? HttpStatus.SERVICE_UNAVAILABLE.getCode() : null;
    }

    /**
     * Keeps a cache from storing the answer to a {@code GET} request for a persisted document that
     * the server does not have: a client registers the document, and then sends the same request.
     */
    void noStoreForMissingDocument(MutableHttpResponse<?> httpResponse, ExecutionResult result, GraphQLRequest request) {
        if (isGet(request) && (hasError(result, GraphQLErrorType.PERSISTED_DOCUMENT_NOT_FOUND)
                || hasError(result, GraphQLErrorType.PERSISTED_DOCUMENT_NOT_SUPPORTED))) {
            httpResponse.getHeaders().set(HttpHeaders.CACHE_CONTROL, "no-store");
        }
    }

    private static boolean isGet(GraphQLRequest request) {
        return request.getHttpRequest() != null && HttpMethod.GET.equals(request.getHttpRequest().getMethod());
    }

    /**
     * @return whether the response is one that legacy status codes answer with {@code 200}
     */
    private boolean isLegacy(@Nullable MediaType responseType) {
        return httpConfiguration.isLegacyStatusCodes() && APPLICATION_JSON_TYPE.equals(responseType);
    }

    private static boolean hasError(ExecutionResult result, ErrorClassification classification) {
        for (GraphQLError error : result.getErrors()) {
            if (error.getErrorType() == classification) {
                return true;
            }
        }
        return false;
    }

    MutableHttpResponse<byte[]> respond(MutableHttpResponse<byte[]> httpResponse, int status, MediaType responseType, Object body) {
        boolean success = status >= MIN_SUCCESS && status <= MAX_SUCCESS;
        MediaType contentType = success && APPLICATION_JSON_TYPE.equals(responseType) ? APPLICATION_JSON_UTF8 : APPLICATION_GRAPHQL_RESPONSE_JSON_UTF8;
        applyStatus(httpResponse, status);
        byte[] bytes;
        try {
            bytes = graphQLJsonSerializer.serializeToBytes(body);
        } catch (RuntimeException e) {
            // e.g. a value in the data or the extensions of the result that the serializer cannot write
            LOG.error("Error serializing GraphQL response: {}", e.getMessage(), e);
            return requestError(httpResponse, HttpStatus.INTERNAL_SERVER_ERROR, executionConfiguration.getErrors().getDefaultMessage());
        }
        return GraphQLMediaTypeNegotiator.varyByAccept(httpResponse)
                .contentType(contentType)
                .body(bytes);
    }

    /**
     * The response to a request that is not a well-formed GraphQL request. With legacy status codes,
     * one that versions before 6.0 executed, answering with {@code 200}, is still answered with
     * {@code 200}.
     *
     * @param e            the error
     * @param responseType the response media type
     * @return the response
     */
    MutableHttpResponse<byte[]> requestError(GraphQLRequestException e, @Nullable MediaType responseType) {
        if (e.isExecutedBefore6() && isLegacy(responseType)) {
            return respond(HttpResponse.ok(), HttpStatus.OK.getCode(), responseType, errors(e.getMessage()));
        }
        return requestError(e.getStatus(), e.getMessage());
    }

    static MutableHttpResponse<byte[]> applyStatus(MutableHttpResponse<byte[]> httpResponse, int status) {
        if (status == PARTIAL_SUCCESS) {
            return httpResponse.status(status, "Partial Success");
        }
        return httpResponse.status(status);
    }

    MutableHttpResponse<byte[]> requestError(HttpStatus status, String message) {
        return requestError(HttpResponse.status(status), status, message);
    }

    MutableHttpResponse<byte[]> requestError(MutableHttpResponse<byte[]> httpResponse, HttpStatus status, String message) {
        return GraphQLMediaTypeNegotiator.varyByAccept(httpResponse.status(status))
                .contentType(APPLICATION_GRAPHQL_RESPONSE_JSON_UTF8)
                .body(graphQLJsonSerializer.serializeToBytes(errors(message)));
    }

    MutableHttpResponse<byte[]> notAcceptable() {
        return requestError(HttpStatus.NOT_ACCEPTABLE, "The response can only be "
                + APPLICATION_GRAPHQL_RESPONSE_JSON + " or " + APPLICATION_JSON);
    }

    MutableHttpResponse<byte[]> failed(MutableHttpResponse<byte[]> httpResponse, Throwable e) {
        Throwable cause = StreamErrors.unwrap(e);
        if (cause instanceof GraphQLRequestException requestException) {
            return requestError(httpResponse, requestException.getStatus(), requestException.getMessage());
        }
        if (cause instanceof HttpStatusException statusException) {
            // thrown by an interceptor, for example to refuse an unauthenticated request
            return requestError(httpResponse, statusException.getStatus(), message(statusException));
        }
        Integer rejectedStatus = httpConfiguration.getExecutionRejectedStatus();
        if (cause instanceof RejectedExecutionException && rejectedStatus != null) {
            return GraphQLMediaTypeNegotiator.varyByAccept(httpResponse.status(rejectedStatus))
                    .contentType(APPLICATION_GRAPHQL_RESPONSE_JSON_UTF8)
                    .body(graphQLJsonSerializer.serializeToBytes(errors(executionConfiguration.getErrors().getDefaultMessage())));
        }
        LOG.error("Error executing GraphQL request: {}", cause.getMessage(), cause);
        return requestError(httpResponse, HttpStatus.INTERNAL_SERVER_ERROR, executionConfiguration.getErrors().getDefaultMessage());
    }

    String defaultErrorMessage() {
        return executionConfiguration.getErrors().getDefaultMessage();
    }

    /**
     * The result of an operation of a batch that failed, e.g. that an interceptor refused, in its
     * place in the response, which the other operations of the batch keep theirs in. The message is
     * that of {@link #failed}.
     *
     * @param e the failure
     * @return the result
     */
    Map<String, Object> failedItem(Throwable e) {
        Throwable cause = StreamErrors.unwrap(e);
        String defaultMessage = executionConfiguration.getErrors().getDefaultMessage();
        if (cause instanceof HttpStatusException statusException) {
            return errors(message(statusException));
        }
        if (cause instanceof GraphQLRequestException) {
            String message = cause.getMessage();
            return errors(message != null ? message : defaultMessage);
        }
        LOG.error("Error executing GraphQL request: {}", cause.getMessage(), cause);
        return errors(defaultMessage);
    }

    private static String message(HttpStatusException statusException) {
        return HttpStatusMessages.message(statusException);
    }

    static Map<String, Object> errors(String message) {
        return Map.of("errors", List.of(Map.of("message", message)));
    }
}
