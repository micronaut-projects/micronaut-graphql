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

import io.micronaut.core.annotation.Internal;
import io.micronaut.http.HttpStatus;

/**
 * An HTTP request that is not a well-formed GraphQL request. It is answered with the status and a
 * GraphQL-shaped error.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Internal
final class GraphQLRequestException extends RuntimeException {

    private final HttpStatus status;
    private final boolean executedBefore6;

    GraphQLRequestException(HttpStatus status, String message) {
        this(status, message, false);
    }

    /**
     * @param status          the status of the response
     * @param message         the message of the error
     * @param executedBefore6 whether versions before 6.0 executed the request, answering the GraphQL
     *                        error with {@code 200}, as legacy status codes still do
     */
    GraphQLRequestException(HttpStatus status, String message, boolean executedBefore6) {
        super(message, null, false, false);
        this.status = status;
        this.executedBefore6 = executedBefore6;
    }

    HttpStatus getStatus() {
        return status;
    }

    /**
     * @return whether versions before 6.0 executed the request, e.g. one without a query as an
     * empty document, and answered the GraphQL error with {@code 200}
     */
    boolean isExecutedBefore6() {
        return executedBefore6;
    }
}
