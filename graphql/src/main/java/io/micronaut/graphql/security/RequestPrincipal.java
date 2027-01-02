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
package io.micronaut.graphql.security;

import graphql.GraphQLContext;
import io.micronaut.core.annotation.Internal;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.http.HttpRequest;
import org.jspecify.annotations.Nullable;

/**
 * Resolves the effective {@link HttpRequest} for a GraphQL execution from the execution context
 * or request object.
 */
@Internal
public final class RequestPrincipal {

    private RequestPrincipal() {
    }

    /**
     * Returns the {@link HttpRequest} stored in {@code context}, falling back to
     * {@code request.getHttpRequest()}.
     *
     * @param request the GraphQL request, or {@code null}
     * @param context the GraphQL context
     * @return the HTTP request, if any
     */
    @SuppressWarnings("java:S1452")
    public static @Nullable HttpRequest<?> httpRequest(@Nullable GraphQLRequest request, GraphQLContext context) {
        HttpRequest<?> httpRequest = context.get(HttpRequest.class);
        if (httpRequest == null) {
            GraphQLRequest effective = request != null ? request : context.get(GraphQLRequest.class);
            httpRequest = effective == null ? null : effective.getHttpRequest();
        }
        return httpRequest;
    }
}
