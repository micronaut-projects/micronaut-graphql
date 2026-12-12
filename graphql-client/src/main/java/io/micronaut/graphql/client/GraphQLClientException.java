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
package io.micronaut.graphql.client;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The errors of a GraphQL response, which a {@link io.micronaut.graphql.client.annotation.GraphQLClient}
 * method that returns the data alone fails with. A method that returns a {@link GraphQLResponse}
 * gives the errors with the data instead.
 *
 * <p>A response that is not a GraphQL response, such as one with an error status whose body is
 * not a GraphQL response, fails with an
 * {@link io.micronaut.http.client.exceptions.HttpClientResponseException} instead.</p>
 *
 * @since 6.0.0
 */
public class GraphQLClientException extends RuntimeException {

    private final transient List<GraphQLResponseError> errors;
    private final transient @Nullable Map<String, Object> data;

    /**
     * @param operation the name of the client method, for the message
     * @param errors    the errors of the response
     * @param data      the data of the response, or null
     */
    public GraphQLClientException(String operation, List<GraphQLResponseError> errors, @Nullable Map<String, Object> data) {
        super("The GraphQL operation of " + operation + " failed: "
                + errors.stream().map(GraphQLResponseError::toString).collect(Collectors.joining("; ")));
        this.errors = List.copyOf(errors);
        this.data = data;
    }

    /**
     * @return the errors of the response
     */
    public List<GraphQLResponseError> getErrors() {
        return errors;
    }

    /**
     * @return the data of the response, which may be partial, or null
     */
    public @Nullable Map<String, Object> getData() {
        return data;
    }
}
