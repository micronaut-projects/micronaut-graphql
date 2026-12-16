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
package io.micronaut.graphql.docs

// tag::imports[]
import graphql.GraphQLContext
import groovy.transform.CompileStatic
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.security.GraphQLRolesResolver
import io.micronaut.graphql.ws.GraphQLWsConnectionInterceptor
import io.micronaut.http.HttpRequest
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton
import org.jspecify.annotations.Nullable
// end::imports[]

// tag::clazz[]
@Singleton
@CompileStatic
class TokenRolesResolver implements GraphQLRolesResolver {

    private final Tokens tokens

    TokenRolesResolver(Tokens tokens) {
        this.tokens = tokens
    }

    @Override
    @Nullable Collection<String> roles(GraphQLRequest request, GraphQLContext context) {
        Map<?, ?> payload = context.get(GraphQLWsConnectionInterceptor.CONNECTION_INIT_PAYLOAD_CONTEXT_KEY)
        def token = payload?.get("token")
        if (token instanceof String) {
            return tokens.roles(token) // <1>
        }
        HttpRequest<?> httpRequest = request.httpRequest
        httpRequest == null ? null
                : httpRequest.getUserPrincipal(Authentication).map(Authentication::getRoles).orElse(null)
    }
}
// end::clazz[]
