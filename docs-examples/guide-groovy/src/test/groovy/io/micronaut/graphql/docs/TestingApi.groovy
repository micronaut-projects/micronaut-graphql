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
import graphql.GraphqlErrorBuilder
import graphql.execution.DataFetcherResult
import groovy.transform.CompileStatic
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Subscription
import org.jspecify.annotations.Nullable
import reactor.core.publisher.Flux

/**
 * The fields the examples of the testing and errors pages use.
 */
@GraphQLApi
@CompileStatic
class TestingApi {

    @Query
    DataFetcherResult<String> partial() {
        DataFetcherResult.<String>newResult()
                .error(GraphqlErrorBuilder.newError()
                        .message("partial failed")
                        .errorType(ErrorType.DataFetchingException)
                        .build())
                .build()
    }

    @Query
    @Nullable Book invalidBook() {
        throw new InvalidBookException(["The title is blank", "The pages are negative"])
    }

    @Subscription
    Flux<Integer> ticks() {
        Flux.range(1, 5)
    }
}
