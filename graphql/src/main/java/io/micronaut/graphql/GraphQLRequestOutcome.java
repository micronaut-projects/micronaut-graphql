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
import io.micronaut.http.exceptions.HttpStatusException;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.CancellationException;

/**
 * How the execution of a request ended, as the {@code graphql.request} timer and the span of an
 * operation record it.
 *
 * @since 6.0.0
 */
@Internal
public enum GraphQLRequestOutcome {

    /**
     * The result has no errors.
     */
    SUCCESS,

    /**
     * The result has errors, such as those of a document that does not parse or validate, or of
     * fields that failed, as Spring for GraphQL classifies it.
     */
    REQUEST_ERROR,

    /**
     * The execution failed with an exception, or an error hides the message of one.
     */
    INTERNAL_ERROR,

    /**
     * The operation did not complete within {@code graphql.execution.timeout}.
     */
    TIMEOUT,

    /**
     * The result was cancelled, for example because the client went away, or the request was
     * stopped because the application is shutting down.
     */
    CANCELLED,

    /**
     * The request was refused without being executed, for example by a depth or complexity
     * limit, a persisted document policy, an operation type that it may not execute, or an
     * interceptor, including one that throws an {@link HttpStatusException} with a 4xx status.
     */
    REJECTED;

    /**
     * @param result the result of a request, if it completed with one
     * @param error  the error the request failed with, if it did
     * @return the outcome
     */
    public static GraphQLRequestOutcome of(@Nullable ExecutionResult result, @Nullable Throwable error) {
        Throwable cause = error == null ? null : StreamErrors.unwrap(error);
        if (cause instanceof CancellationException) {
            return CANCELLED;
        }
        if (cause instanceof HttpStatusException refusal && isClientError(refusal)) {
            return REJECTED;
        }
        if (cause != null || result == null) {
            return INTERNAL_ERROR;
        }
        if (result.getErrors().isEmpty()) {
            return SUCCESS;
        }
        // without data, the error is about the operation; with data, it is that of a field
        if (!result.isDataPresent()) {
            return ofOperationErrors(result);
        }
        return hasError(result, GraphQLErrorType.INTERNAL_ERROR) ? INTERNAL_ERROR : REQUEST_ERROR;
    }

    private static GraphQLRequestOutcome ofOperationErrors(ExecutionResult result) {
        if (hasError(result, GraphQLErrorType.TIMEOUT)) {
            return TIMEOUT;
        }
        if (hasError(result, GraphQLErrorType.UNAVAILABLE)) {
            return CANCELLED;
        }
        if (hasError(result, GraphQLErrorType.INTERNAL_ERROR)) {
            return INTERNAL_ERROR;
        }
        // not executed: a document that does not parse or validate, or a malformed request, or else a refusal
        for (GraphQLError e : result.getErrors()) {
            ErrorClassification type = e.getErrorType();
            if (type != ErrorType.InvalidSyntax && type != ErrorType.ValidationError && type != GraphQLErrorType.BAD_REQUEST) {
                return REJECTED;
            }
        }
        return REQUEST_ERROR;
    }

    private static boolean isClientError(HttpStatusException e) {
        int code = e.getStatus().getCode();
        return code >= 400 && code < 500;
    }

    private static boolean hasError(ExecutionResult result, ErrorClassification type) {
        for (GraphQLError e : result.getErrors()) {
            if (e.getErrorType() == type) {
                return true;
            }
        }
        return false;
    }
}
