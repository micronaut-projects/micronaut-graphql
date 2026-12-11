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
import io.micronaut.http.HttpRequest;
import io.micronaut.security.authentication.Authentication;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.util.Collection;

/**
 * The roles of the {@link Authentication} that Micronaut Security found for the HTTP request of
 * a GraphQL request, the one that opened the connection for graphql-ws.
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
        HttpRequest<?> httpRequest = request.getHttpRequest();
        if (httpRequest == null) {
            return null;
        }
        return httpRequest.getUserPrincipal(Authentication.class).map(Authentication::getRoles).orElse(null);
    }
}
