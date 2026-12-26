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
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.graphql.annotation.GraphQLError
import jakarta.inject.Singleton
import reactor.core.publisher.Flux

/**
 * Subscriptions whose sources fail, which the specs of both protocols that stream share. A spec
 * adds the beans with the property {@code spec.source-errors}.
 */
class SourceErrorsFixture {

    @Factory
    @Requires(property = "spec.source-errors", value = "true")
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
    @Requires(property = "spec.source-errors", value = "true")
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
