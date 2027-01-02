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

/**
 * Classifications of the errors Micronaut GraphQL itself reports. They appear in an error's
 * {@code extensions.classification}.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
public enum GraphQLErrorType implements ErrorClassification {

    /**
     * An exception was thrown while fetching data and its message is hidden.
     */
    INTERNAL_ERROR,

    /**
     * The request may not execute an operation of this type, for example a mutation sent with
     * {@code GET}.
     */
    OPERATION_NOT_ALLOWED,

    /**
     * The operation ran longer than {@code graphql.execution.timeout} and was cancelled, or a
     * field ran longer than its field timeout.
     */
    TIMEOUT,

    /**
     * The request could not be executed, for example because its body is not a GraphQL request,
     * or its document is longer than {@code graphql.execution.limits.max-document-length}.
     */
    BAD_REQUEST,

    /**
     * A field needs an authenticated user, and the request is not authenticated.
     *
     * @since 6.0.0
     */
    UNAUTHORIZED,

    /**
     * The user may not access a field.
     *
     * @since 6.0.0
     */
    FORBIDDEN,

    /**
     * The request names a persisted document that does not exist.
     *
     * @since 6.0.0
     */
    PERSISTED_DOCUMENT_NOT_FOUND,

    /**
     * The request names a persisted document, which the server does not support.
     *
     * @since 6.0.0
     */
    PERSISTED_DOCUMENT_NOT_SUPPORTED,

    /**
     * The request sends a document that is not a trusted persisted document, which is all that
     * may be executed.
     *
     * @since 6.0.0
     */
    PERSISTED_DOCUMENT_REQUIRED,

    /**
     * The operation defers a fragment with {@code @defer}, and the request cannot receive
     * incremental results, such as an HTTP request whose {@code Accept} header does not allow
     * {@code multipart/mixed}.
     *
     * @since 6.0.0
     * @see GraphQLRequest#isIncrementalDelivery()
     */
    INCREMENTAL_DELIVERY_NOT_ACCEPTED,

    /**
     * The result had more errors than {@code graphql.execution.limits.max-errors}: this error
     * replaces those beyond the limit, and says how many there were.
     *
     * @since 6.0.0
     */
    TOO_MANY_ERRORS,

    /**
     * The operation was stopped, without completing, because the application is shutting down.
     *
     * @since 6.0.0
     */
    UNAVAILABLE
}
