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
package io.micronaut.graphql

import graphql.ErrorType
import graphql.ExecutionResult
import graphql.GraphqlErrorBuilder
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import spock.lang.Specification

import java.util.concurrent.CancellationException
import java.util.concurrent.CompletionException

class GraphQLRequestOutcomeSpec extends Specification {

    void "the outcome of #description is #outcome"() {
        expect:
        GraphQLRequestOutcome.of(result, error) == outcome

        where:
        description                       | result                                         | error                                                         | outcome
        "a result without errors"         | ExecutionResult.newExecutionResult().data([:]).build() | null                                                  | GraphQLRequestOutcome.SUCCESS
        "data and errors"                 | withData(error(ErrorType.DataFetchingException))       | null                                                  | GraphQLRequestOutcome.REQUEST_ERROR
        "a hidden exception"              | withData(error(GraphQLErrorType.INTERNAL_ERROR))       | null                                                  | GraphQLRequestOutcome.INTERNAL_ERROR
        "a document that does not parse"  | notExecuted(error(ErrorType.InvalidSyntax))            | null                                                  | GraphQLRequestOutcome.REQUEST_ERROR
        "an invalid document"             | notExecuted(error(ErrorType.ValidationError))          | null                                                  | GraphQLRequestOutcome.REQUEST_ERROR
        "a depth limit"                   | notExecuted(error(ErrorType.ExecutionAborted))         | null                                                  | GraphQLRequestOutcome.REJECTED
        "a refusal"                       | notExecuted(error(GraphQLErrorType.FORBIDDEN))         | null                                                  | GraphQLRequestOutcome.REJECTED
        "a timeout"                       | notExecuted(error(GraphQLErrorType.TIMEOUT))           | null                                                  | GraphQLRequestOutcome.TIMEOUT
        "a shutdown"                      | notExecuted(error(GraphQLErrorType.UNAVAILABLE))       | null                                                  | GraphQLRequestOutcome.CANCELLED
        "a field that timed out"          | withData(error(GraphQLErrorType.TIMEOUT))              | null                                                  | GraphQLRequestOutcome.REQUEST_ERROR
        "a field stopped at shutdown"     | withData(error(GraphQLErrorType.UNAVAILABLE))          | null                                                  | GraphQLRequestOutcome.REQUEST_ERROR
        "a cancellation"                  | null                                                   | new CancellationException()                           | GraphQLRequestOutcome.CANCELLED
        "a wrapped cancellation"          | null                                                   | new CompletionException(new CancellationException())  | GraphQLRequestOutcome.CANCELLED
        "an exception"                    | null                                                   | new IllegalStateException()                           | GraphQLRequestOutcome.INTERNAL_ERROR
        "a 4xx refusal"                   | null                                                   | new HttpStatusException(HttpStatus.FORBIDDEN, "no")           | GraphQLRequestOutcome.REJECTED
        "a wrapped 4xx refusal"           | null                                                   | new CompletionException(new HttpStatusException(HttpStatus.UNAUTHORIZED, "no")) | GraphQLRequestOutcome.REJECTED
        "a 5xx status exception"          | null                                                   | new HttpStatusException(HttpStatus.SERVICE_UNAVAILABLE, "down") | GraphQLRequestOutcome.INTERNAL_ERROR
    }

    private static graphql.GraphQLError error(graphql.ErrorClassification type) {
        return GraphqlErrorBuilder.newError().message("error").errorType(type).build()
    }

    private static ExecutionResult withData(graphql.GraphQLError error) {
        return ExecutionResult.newExecutionResult().data([a: null]).addError(error).build()
    }

    private static ExecutionResult notExecuted(graphql.GraphQLError error) {
        return ExecutionResult.newExecutionResult().addError(error).build()
    }
}
