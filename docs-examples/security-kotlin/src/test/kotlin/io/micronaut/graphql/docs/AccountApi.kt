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
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.security.annotation.Secured
import io.micronaut.security.rules.SecurityRule
import jakarta.annotation.security.RolesAllowed
// end::imports[]

// tag::clazz[]
@GraphQLApi
@Secured(SecurityRule.IS_AUTHENTICATED) // <1>
class AccountApi(private val accountRepository: AccountRepository) {

    @Query
    @Secured(SecurityRule.IS_ANONYMOUS) // <2>
    fun hello(): String = "world"

    @Query
    @RolesAllowed("ADMIN") // <3>
    fun accounts(): Int? = accountRepository.count()
}
// end::clazz[]
