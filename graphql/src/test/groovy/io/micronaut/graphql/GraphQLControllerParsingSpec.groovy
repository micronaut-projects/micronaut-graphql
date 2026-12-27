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

import graphql.ExecutionResult
import graphql.parser.ParserOptions
import graphql.parser.ParsingListener
import io.micronaut.http.HttpRequest
import io.micronaut.http.MediaType
import io.micronaut.json.JsonMapper
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService

/**
 * The controller parses the document of a request that accepts a stream as well as a JSON response
 * only to tell interceptors which of them it is likely to be.
 */
class GraphQLControllerParsingSpec extends Specification {

    void "a document that #holds is #parsing by the controller, and its request reports the transport #transport"() {
        given: "a controller that counts the tokens it parses, and an executor that parses nothing"
        ParserOptions defaults = ParserOptions.defaultOperationParserOptions
        int tokens = 0
        ParserOptions.setDefaultOperationParserOptions(defaults.transform { builder ->
            builder.parsingListener({ token -> tokens++ } as ParsingListener)
        })
        GraphQLRequest executed = null
        GraphQLExecutor executor = { GraphQLRequest request ->
            executed = request
            CompletableFuture.completedFuture(ExecutionResult.newExecutionResult().data([a: 1]).build())
        } as GraphQLExecutor
        GraphQLController controller = new GraphQLController(executor, new JacksonGraphQLJsonSerializer(JsonMapper.createDefault()),
                new GraphQLHttpConfiguration(), new GraphQLExecutionConfiguration(), Stub(ExecutorService))

        when:
        controller.post(null, null, null, null, HttpRequest.POST("/graphql", JsonMapper.createDefault().writeValueAsBytes([query: document]))
                .contentType(MediaType.APPLICATION_JSON_TYPE)
                .accept(MediaType.APPLICATION_JSON_TYPE, MediaType.TEXT_EVENT_STREAM_TYPE)).toCompletableFuture().join()

        then:
        (tokens > 0) == parsed
        executed.document == document
        executed.transport == transport

        cleanup:
        ParserOptions.setDefaultOperationParserOptions(defaults)

        where:
        holds                                    | document                         || parsed | transport
        "does not name a subscription"           | "{ a }"                          || false  | GraphQLRequest.Transport.HTTP
        "holds a subscription"                   | "subscription { a }"             || true   | GraphQLRequest.Transport.SSE
        "names a subscription in a query"        | "{ a(kind: \"subscription\") }"  || false  | GraphQLRequest.Transport.HTTP
        "has a top-level subscription after a comment" | "# comment\nsubscription { a }" || true | GraphQLRequest.Transport.SSE
        "ends a comment with a carriage return"  | "# comment\rsubscription { a }"  || true   | GraphQLRequest.Transport.SSE
        "ends a comment at the end"              | "{ a } # subscription"           || false  | GraphQLRequest.Transport.HTTP
        "has a field named subscription"         | "query Q { subscription }"       || false  | GraphQLRequest.Transport.HTTP
        "has a name that starts so"              | "query subscriptions { a }"      || false  | GraphQLRequest.Transport.HTTP
        "has a string with an escaped quote"     | 'query Q($a: String = "\\"{") { a } subscription S { a }' || true | GraphQLRequest.Transport.HTTP
        "has a block string"                     | 'query Q($a: String = """{ \\""" " subscription""") { a }' || false | GraphQLRequest.Transport.HTTP
        "has a subscription after a block string" | 'query Q($a: String = """{""") { a } subscription S { a }' || true | GraphQLRequest.Transport.HTTP
        parsing = parsed ? "parsed" : "not parsed"
    }
}
