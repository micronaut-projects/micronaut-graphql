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

import graphql.ErrorType
import graphql.GraphQLError
import graphql.execution.DataFetcherResult
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Subscription
import reactor.core.publisher.Flux

/**
 * The fields the examples of the testing and errors pages use.
 */
@GraphQLApi
class TestingApi {

    @Query
    fun partial(): DataFetcherResult<String?> =
        DataFetcherResult.newResult<String?>()
            .error(GraphQLError.newError()
                .message("partial failed")
                .errorType(ErrorType.DataFetchingException)
                .build())
            .build()

    @Query
    fun invalidBook(): Book? = throw InvalidBookException(listOf("The title is blank", "The pages are negative"))

    @Subscription
    fun ticks(): Flux<Int> = Flux.range(1, 5)
}
