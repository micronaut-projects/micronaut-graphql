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

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import graphql.GraphQLContext;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.graphql.ws.GraphQLWsConnectionInterceptor;
import io.micronaut.http.HttpRequest;
import io.micronaut.security.authentication.Authentication;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.security.Principal;
import java.util.Collection;
import java.util.List;

/**
 * The roles of the {@link Authentication} that a graphql-ws connection interceptor put into the
 * context of the connection, or else of the one that Micronaut Security found for the HTTP request
 * of a GraphQL request, the one that opened the connection for graphql-ws.
 *
 * @since 6.0.0
 */
@Internal
@Singleton
@Requires(classes = Authentication.class)
@Requires(missingBeans = GraphQLRolesResolver.class)
final class AuthenticationRolesResolver implements GraphQLRolesResolver {

    @Override
    public @Nullable Collection<String> roles(GraphQLRequest request, GraphQLContext context) {
        if (context.hasKey(GraphQLWsConnectionInterceptor.PRINCIPAL_CONTEXT_KEY)) {
            // whatever it is, the user of the request that opened the connection is not the user
            Object principal = context.get(GraphQLWsConnectionInterceptor.PRINCIPAL_CONTEXT_KEY);
            if (principal instanceof Authentication authentication) {
                return authentication.getRoles();
            }
            return principal instanceof Principal ? List.of() : null;
        }
        HttpRequest<?> httpRequest = RequestPrincipal.httpRequest(request, context);
        if (httpRequest == null) {
            return null;
        }
        return httpRequest.getUserPrincipal()
                .map(principal -> principal instanceof Authentication authentication ? authentication.getRoles() : List.<String>of())
                .orElse(null);
    }
}
