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
import graphql.GraphQL
import graphql.schema.DataFetcher
import graphql.schema.DataFetchingEnvironment
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.graphql.annotation.GraphQLError
import io.micronaut.http.HttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.json.JsonMapper
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

class SubscriptionSourceErrorsSseSpec extends Specification {

    @Shared
    @AutoCleanup
    EmbeddedServer embeddedServer = ApplicationContext.run(EmbeddedServer, [
            "spec.name": "SubscriptionSourceErrorsSseSpec",
            "graphql.execution.errors.show-messages-for": [ShownException.name]])

    @Shared
    @AutoCleanup
    HttpClient httpClient = embeddedServer.applicationContext.createBean(HttpClient, embeddedServer.URL)

    void "the #field failure of a source ends the stream with the error of the field"() {
        when:
        List<Map> events = events("subscription { alias: $field }")

        then:
        events*.name == ["next"] * (before + 1) + ["complete"]
        Map error = events[before].data.errors[0]
        events[before].data.keySet() == ["errors"] as Set
        error.message == message
        error.path == ["alias"]
        error.locations == [[line: 1, column: 16]]
        error.extensions.classification == classification
        (error.extensions.errorId != null) == (classification == "INTERNAL_ERROR")
        !events.toString().contains("internal detail")

        where:
        field     | before | message                 | classification
        "handled" | 1      | "Handled handled"       | "DataFetchingException"
        "shown"   | 0      | "Shown to the client"   | "DataFetchingException"
        "masked"  | 0      | "Internal server error" | "INTERNAL_ERROR"
    }

    void "a failure that a handler reports no error for just ends the stream"() {
        expect:
        events("subscription { silent }")*.name == ["complete"]
    }

    private List<Map> events(String query) {
        JsonMapper mapper = embeddedServer.applicationContext.getBean(JsonMapper)
        String body = httpClient.toBlocking().retrieve(HttpRequest.POST("/graphql", [query: query]).accept("text/event-stream"))
        body.split(/\r?\n\r?\n/).findAll { it.startsWith("event:") || it.contains("\nevent:") }.collect { String block ->
            Map<String, String> fields = block.readLines().collectEntries { String line ->
                int colon = line.indexOf(':')
                [line.substring(0, colon), line.substring(colon + 1).trim()]
            }
            [name: fields.event, data: fields.data ? mapper.readValue(fields.data, Map) : null]
        }
    }

    @Factory
    @Requires(property = "spec.name", value = "SubscriptionSourceErrorsSseSpec")
    static class SchemaFactory {

        @Bean
        @Singleton
        GraphQL graphQL() {
            def registry = new SchemaParser().parse("""
                type Query { hello: String }
                type Subscription { handled: Int, shown: Int, masked: Int, silent: Int }
            """)
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Subscription")
                            .dataFetcher("handled", { Flux.just(1).concatWith(Flux.error(new HandledException())) } as DataFetcher)
                            .dataFetcher("shown", { Flux.error(new ShownException()) } as DataFetcher)
                            .dataFetcher("masked", { Flux.error(new IllegalStateException("internal detail")) } as DataFetcher)
                            .dataFetcher("silent", { Flux.error(new SilencedException()) } as DataFetcher))
                    .build()
            return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "SubscriptionSourceErrorsSseSpec")
    static class Errors {

        @GraphQLError
        graphql.GraphQLError handled(HandledException exception, DataFetchingEnvironment environment) {
            return graphql.GraphQLError.newError()
                    .message("Handled " + environment.field.name)
                    .errorType(ErrorType.DataFetchingException)
                    .build()
        }

        @GraphQLError
        List<graphql.GraphQLError> silenced(SilencedException exception) {
            return []
        }
    }

    static class SilencedException extends RuntimeException {
    }

    static class HandledException extends RuntimeException {
    }

    static class ShownException extends RuntimeException {
        ShownException() {
            super("Shown to the client")
        }
    }
}
