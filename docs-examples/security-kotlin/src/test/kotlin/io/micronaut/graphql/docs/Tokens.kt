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

import jakarta.inject.Singleton

/**
 * The tokens of the example, which a graphql-ws client sends in its connection_init payload.
 */
@Singleton
class Tokens {

    private val roles = mapOf("token-root" to listOf("ADMIN"), "token-alice" to listOf("USER"))
    private val users = mapOf("token-root" to "root", "token-alice" to "alice")

    fun roles(token: String): Collection<String>? = roles[token]

    /**
     * @return the name of the user whose token it is, if any
     */
    fun user(token: String?): String? = users[token]
}
