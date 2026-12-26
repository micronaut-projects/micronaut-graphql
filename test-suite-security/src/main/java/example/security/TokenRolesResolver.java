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
package example.security;

import graphql.GraphQLContext;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.graphql.security.GraphQLRolesResolver;
import io.micronaut.graphql.ws.GraphQLWsConnectionInterceptor;
import io.micronaut.http.HttpRequest;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.util.StringUtils;
import jakarta.inject.Singleton;

import java.util.Collection;
import java.util.Map;

/**
 * The roles of the user of an HTTP request, or, for a graphql-ws connection, of the user whose
 * token is in the payload of its {@code connection_init} message.
 */
@Singleton
@Requires(property = "example.token-roles", value = StringUtils.TRUE)
class TokenRolesResolver implements GraphQLRolesResolver {

    @Override
    public @Nullable Collection<String> roles(GraphQLRequest request, GraphQLContext context) {
        Map<?, ?> payload = context.get(GraphQLWsConnectionInterceptor.CONNECTION_INIT_PAYLOAD_CONTEXT_KEY);
        if (payload != null && payload.get("token") instanceof String token) {
            return Users.rolesOfToken(token);
        }
        HttpRequest<?> httpRequest = request.getHttpRequest();
        return httpRequest == null ? null : httpRequest.getUserPrincipal(Authentication.class).map(Authentication::getRoles).orElse(null);
    }
}
