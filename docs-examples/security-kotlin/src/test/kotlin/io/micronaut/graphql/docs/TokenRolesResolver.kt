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
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.security.GraphQLRolesResolver
import io.micronaut.graphql.ws.GraphQLWsConnectionInterceptor
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton
// end::imports[]

// tag::clazz[]
@Singleton
class TokenRolesResolver(private val tokens: Tokens) : GraphQLRolesResolver {

    override fun roles(request: GraphQLRequest, context: GraphQLContext): Collection<String>? {
        val payload = context.get<Map<*, *>>(GraphQLWsConnectionInterceptor.CONNECTION_INIT_PAYLOAD_CONTEXT_KEY)
        val token = payload?.get("token")
        if (token is String) {
            return tokens.roles(token) // <1>
        }
        return request.httpRequest
            ?.getUserPrincipal(Authentication::class.java)
            ?.map { it.roles }
            ?.orElse(null)
    }
}
// end::clazz[]
