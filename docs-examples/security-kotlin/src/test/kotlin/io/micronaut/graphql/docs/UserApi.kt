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
import io.micronaut.graphql.annotation.ContextValue
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.ws.GraphQLWsConnectionInterceptor
import io.micronaut.security.authentication.Authentication
import java.security.Principal
// end::imports[]

/**
 * The fields of the examples of the user of a request.
 */
@GraphQLApi
class UserApi(private val accountRepository: AccountRepository, private val tokens: Tokens) {

    // tag::user[]
    @Query
    fun account(authentication: Authentication): Account = // <1>
        accountRepository.findByOwner(authentication.name)

    @Query
    fun greeting(authentication: Authentication?): String = // <2>
        if (authentication == null) "Hello" else "Hello ${authentication.name}"
    // end::user[]

    // tag::me[]
    @Query
    fun me(@ContextValue(GraphQLWsConnectionInterceptor.CONNECTION_INIT_PAYLOAD_CONTEXT_KEY) payload: Map<String, Any>?,
           authentication: Authentication?): String? {
        if (payload == null) { // a request over HTTP
            return authentication?.name
        }
        // the token of the connection's connection_init message, which the client may send as any value
        val token = payload["token"] as? String ?: return null
        return tokens.user(token)
    }
    // end::me[]

    @Query
    fun whoami(principal: Principal): String = principal.name
}
