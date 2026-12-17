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
import graphql.ErrorType
import graphql.GraphQLError
import groovy.transform.CompileStatic
import io.micronaut.context.annotation.Requires
import io.micronaut.graphql.GraphQLExceptionHandler
import jakarta.inject.Singleton
// end::imports[]

@Requires(property = "spec.name", value = "BookNotFoundHandlerTest")
// tag::clazz[]
@Singleton
@CompileStatic
class BookNotFoundHandler implements GraphQLExceptionHandler<BookNotFoundException> {

    @Override
    GraphQLError handle(BookNotFoundException exception, GraphQLError error) {
        GraphQLError.newError()
                .message("No such book: ${exception.id}")
                .errorType(ErrorType.DataFetchingException)
                .build() // <1>
    }
}
// end::clazz[]
