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

import io.micronaut.http.MediaType;

/**
 * The media types of the GraphQL over HTTP specification.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
public final class GraphQLMediaType {

    /**
     * The GraphQL response media type, {@value}.
     */
    public static final String APPLICATION_GRAPHQL_RESPONSE_JSON = "application/graphql-response+json";

    /**
     * The GraphQL response media type.
     */
    public static final MediaType APPLICATION_GRAPHQL_RESPONSE_JSON_TYPE = MediaType.of(APPLICATION_GRAPHQL_RESPONSE_JSON);

    /**
     * The GraphQL response media type with its UTF-8 charset, as responses are labelled.
     */
    public static final MediaType APPLICATION_GRAPHQL_RESPONSE_JSON_UTF8 = MediaType.of(APPLICATION_GRAPHQL_RESPONSE_JSON + ";charset=utf-8");

    /**
     * The JSON media type with its UTF-8 charset, as responses are labelled.
     */
    public static final MediaType APPLICATION_JSON_UTF8 = MediaType.of(MediaType.APPLICATION_JSON + ";charset=utf-8");

    private GraphQLMediaType() {
    }
}
