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
package io.micronaut.graphql.docs;

// tag::imports[]
import graphql.ErrorType;
import graphql.GraphQLError;
import graphql.schema.DataFetchingEnvironment;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;

import java.util.List;
// end::imports[]

@Requires(property = "spec.name", value = "BookErrorsTest")
// tag::clazz[]
@Singleton
public class BookErrors {

    @io.micronaut.graphql.annotation.GraphQLError // <1>
    GraphQLError notFound(BookNotFoundException exception, DataFetchingEnvironment environment) {
        return GraphQLError.newError()
                .message("No book " + environment.getArgument("id"))
                .errorType(ErrorType.DataFetchingException)
                .build();
    }

    @io.micronaut.graphql.annotation.GraphQLError
    List<GraphQLError> invalid(InvalidBookException exception) { // <2>
        return exception.getViolations().stream()
                .map(violation -> GraphQLError.newError().message(violation).build())
                .toList();
    }
}
// end::clazz[]
