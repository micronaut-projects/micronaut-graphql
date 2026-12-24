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
package io.micronaut.graphql.binding;

import graphql.GraphQLContext;
import graphql.GraphqlErrorException;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.GraphQLErrorType;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.graphql.ws.GraphQLWsConnectionInterceptor;
import io.micronaut.http.HttpRequest;
import org.jspecify.annotations.Nullable;

import java.security.Principal;
import java.util.Optional;

/**
 * Binds a parameter of a resolver method that is the user of the request, such as Micronaut
 * Security's {@code Authentication}, or an {@link Optional} of one, as Micronaut binds it for a
 * controller: from the user principal of the HTTP request, which for graphql-ws is the request that
 * opened the connection, unless a connection interceptor put the user of the connection into its
 * context. A parameter that is neither nullable nor an {@code Optional} needs an authenticated
 * request, and its field fails with an {@code UNAUTHORIZED} error without one.
 *
 * @since 6.0.0
 */
@Internal
final class PrincipalBinding {

    private final Class<? extends Principal> type;
    private final boolean optional;
    private final boolean nullable;

    private PrincipalBinding(Class<? extends Principal> type, boolean optional, boolean nullable) {
        this.type = type;
        this.optional = optional;
        this.nullable = nullable;
    }

    /**
     * @param argument a parameter of a resolver method
     * @return its binding, or {@code null} if it is not the user of the request
     */
    @SuppressWarnings("unchecked")
    static @Nullable PrincipalBinding of(Argument<?> argument) {
        if (argument.getType() == Optional.class) {
            Class<?> element = argument.getFirstTypeVariable().<Class<?>>map(Argument::getType).orElse(Object.class);
            return Principal.class.isAssignableFrom(element)
                    ? new PrincipalBinding((Class<? extends Principal>) element, true, true)
                    : null;
        }
        return Principal.class.isAssignableFrom(argument.getType())
                ? new PrincipalBinding((Class<? extends Principal>) argument.getType(), false, argument.isNullable())
                : null;
    }

    /**
     * @param context the GraphQL context of the operation
     * @return the value of the parameter
     */
    @Nullable Object bind(GraphQLContext context) {
        if (context.hasKey(GraphQLWsConnectionInterceptor.PRINCIPAL_CONTEXT_KEY)) {
            // one of another type is not replaced by the user of the request that opened the connection
            Object principal = context.get(GraphQLWsConnectionInterceptor.PRINCIPAL_CONTEXT_KEY);
            return value(type.isInstance(principal) ? type.cast(principal) : null);
        }
        return bind(httpRequest(context));
    }

    /**
     * The HTTP request of an operation, as every resolver method sees it: the one in its GraphQL
     * context, which a customizer may have replaced, or else that of its {@link GraphQLRequest}.
     *
     * @param context the GraphQL context of the operation
     * @return the HTTP request, if any
     */
    @SuppressWarnings("java:S1452") // the type of the body is not known
    static @Nullable HttpRequest<?> httpRequest(GraphQLContext context) {
        HttpRequest<?> httpRequest = context.get(HttpRequest.class);
        if (httpRequest == null) {
            GraphQLRequest request = context.get(GraphQLRequest.class);
            httpRequest = request == null ? null : request.getHttpRequest();
        }
        return httpRequest;
    }

    /**
     * @param httpRequest the HTTP request of the operation, if any
     * @return the value of the parameter
     */
    @Nullable Object bind(@Nullable HttpRequest<?> httpRequest) {
        return value(httpRequest == null ? null : httpRequest.getUserPrincipal(type).orElse(null));
    }

    private @Nullable Object value(@Nullable Principal principal) {
        if (optional) {
            return Optional.ofNullable(principal);
        }
        if (principal == null && !nullable) {
            throw GraphqlErrorException.newErrorException()
                    .message("Unauthorized")
                    .errorClassification(GraphQLErrorType.UNAUTHORIZED)
                    .build();
        }
        return principal;
    }
}
