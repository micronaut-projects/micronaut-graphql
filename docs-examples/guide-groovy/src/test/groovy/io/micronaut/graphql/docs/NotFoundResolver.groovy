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
import io.micronaut.graphql.GraphQLExceptionResolver
import jakarta.inject.Singleton
import org.jspecify.annotations.Nullable
// end::imports[]

// tag::clazz[]
@Singleton
@CompileStatic
class NotFoundResolver implements GraphQLExceptionResolver {

    @Override
    @Nullable GraphQLError resolve(Throwable exception, GraphQLError error) {
        if (exception instanceof BookNotFoundException) {
            return GraphQLError.newError()
                    .message("No such book")
                    .path(error.path)
                    .locations(error.locations)
                    .errorType(ErrorType.DataFetchingException)
                    .build()
        }
        return null // <1>
    }
}
// end::clazz[]
