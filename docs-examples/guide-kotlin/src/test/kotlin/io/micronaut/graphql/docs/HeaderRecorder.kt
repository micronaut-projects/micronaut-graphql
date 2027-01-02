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

import graphql.ExecutionResult
import io.micronaut.context.annotation.Requires
import io.micronaut.graphql.GraphQLInterceptor
import io.micronaut.graphql.GraphQLRequest
import jakarta.inject.Singleton
import java.util.concurrent.CompletionStage

/**
 * Records the headers of the last request that BookHttpTest sends, as the server receives them.
 */
@Requires(property = "spec.name", value = "BookHttpTest")
@Singleton
class HeaderRecorder : GraphQLInterceptor {

    @Volatile
    var headers: Map<String, String> = emptyMap()
        private set

    override fun intercept(request: GraphQLRequest, chain: GraphQLInterceptor.Chain): CompletionStage<ExecutionResult> {
        val httpRequest = request.httpRequest
        headers = listOf("X-Request-Id", "Accept-Language")
            .mapNotNull { name -> httpRequest?.headers?.findFirst(name)?.orElse(null)?.let { name to it } }
            .toMap()
        return chain.proceed(request)
    }
}
