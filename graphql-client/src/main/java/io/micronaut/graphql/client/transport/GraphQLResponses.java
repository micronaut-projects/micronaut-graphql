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
package io.micronaut.graphql.client.transport;

import io.micronaut.core.annotation.Internal;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.json.tree.JsonNode;
import org.jspecify.annotations.Nullable;

/**
 * What the transports know of GraphQL responses.
 *
 * @since 6.0.0
 */
@Internal
public final class GraphQLResponses {

    /**
     * The media type of a GraphQL over HTTP response.
     */
    public static final String APPLICATION_GRAPHQL_RESPONSE_JSON = "application/graphql-response+json";

    /**
     * What a GraphQL response needs, for messages.
     */
    public static final String REQUIREMENTS = "it needs data, an object or null, or errors, a non-empty list of errors with messages";

    private GraphQLResponses() {
    }

    /**
     * A GraphQL response is an object with data, an object or null, or errors, or both. Its
     * errors, if any, are a non-empty list of errors, each with a message.
     *
     * @param response the body of a response
     * @return whether it is a GraphQL response
     */
    public static boolean isResponse(@Nullable JsonNode response) {
        if (response == null || !response.isObject()) {
            return false;
        }
        JsonNode data = response.get("data");
        if (response.get("errors") != null) {
            return isErrorResponse(response);
        }
        return data != null && (data.isNull() || data.isObject());
    }

    /**
     * The body of a response with an error status is taken for a GraphQL response only if it is
     * the response to a request with errors: a non-empty list of errors, each with a message, and
     * data, if any, that is an object or null.
     *
     * @param response the body of a response
     * @return whether it is a GraphQL response with errors
     */
    public static boolean isErrorResponse(@Nullable JsonNode response) {
        if (response == null || !response.isObject()) {
            return false;
        }
        JsonNode errors = response.get("errors");
        if (errors == null || !errors.isArray() || errors.size() == 0) {
            return false;
        }
        for (JsonNode error : errors.values()) {
            JsonNode message = error.isObject() ? error.get("message") : null;
            if (message == null || !message.isString()) {
                return false;
            }
        }
        JsonNode data = response.get("data");
        return data == null || data.isNull() || data.isObject();
    }

    /**
     * @param response a response
     * @param cause    the exception of the client, or null
     * @return the exception that a response that is not a GraphQL response fails with
     */
    static HttpClientResponseException notGraphQL(HttpResponse<?> response, @Nullable Throwable cause) {
        return new HttpClientResponseException("The response is not a GraphQL response: " + response.getStatus().getCode()
                + " " + response.reason(), cause, response, null);
    }
}
