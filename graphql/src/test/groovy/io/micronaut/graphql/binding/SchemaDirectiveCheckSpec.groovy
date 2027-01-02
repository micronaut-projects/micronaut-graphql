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
package io.micronaut.graphql.binding

import graphql.GraphQL
import graphql.schema.DataFetcher
import graphql.schema.GraphQLFieldDefinition
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaDirectiveWiring
import graphql.schema.idl.SchemaDirectiveWiringEnvironment
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.context.exceptions.BeanInstantiationException
import io.micronaut.context.exceptions.ConfigurationException
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import jakarta.inject.Singleton
import spock.lang.Specification

import java.util.concurrent.CompletionStage

class SchemaDirectiveCheckSpec extends Specification {

    static final String SPEC = "SchemaDirectiveCheckSpec"

    void "startup fails when schema applies unwired directives across schema locations"() {
        given:
        ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])

        when:
        context.getBean(GraphQL)

        then:
        def e = thrown(BeanInstantiationException)
        e.cause instanceof ConfigurationException
        e.cause.message.contains("@auth")
        e.cause.message.contains("Query.secret")
        e.cause.message.contains("Book")
        e.cause.message.contains("Query.secret(flag)")
        e.cause.message.contains("Filter.term")
        e.cause.message.contains("Kind.ONE")

        cleanup:
        context.close()
    }

    void "startup succeeds when directive is declared inert"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "graphql.schema.inert-directives": ["auth"]
        ])

        when:
        GraphQL graphQL = context.getBean(GraphQL)

        then:
        graphQL != null

        cleanup:
        context.close()
    }

    void "startup succeeds when directive check is disabled"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "graphql.schema.check-unwired-directives": "false"
        ])

        when:
        GraphQL graphQL = context.getBean(GraphQL)

        then:
        graphQL != null

        cleanup:
        context.close()
    }

    void "startup succeeds when directive has a SchemaDirectiveWiring"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "spec.wire": "true"
        ])

        when:
        def result = context.getBean(GraphQLExecutor)
            .execute(GraphQLRequest.builder('{ secret(flag: true) }').build())
            .toCompletableFuture()
            .join()

        then:
        result.errors.isEmpty()
        result.getData() == [secret: "WIRED:top-secret"]

        cleanup:
        context.close()
    }

    void "startup succeeds with custom ExecutableSchemaFactory"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "spec.schema-factory": "true"
        ])

        when:
        GraphQL graphQL = context.getBean(GraphQL)

        then:
        graphQL != null

        cleanup:
        context.close()
    }

    void "startup succeeds when a global SchemaDirectiveWiring is registered"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "spec.global-wiring": "true"
        ])

        when:
        GraphQL graphQL = context.getBean(GraphQL)

        then:
        graphQL != null

        cleanup:
        context.close()
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Schema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                directive @auth on OBJECT | FIELD_DEFINITION | ARGUMENT_DEFINITION | INPUT_FIELD_DEFINITION | ENUM_VALUE
                type Query {
                    secret(flag: Boolean @auth): String! @auth @deprecated(reason: "test")
                }
                type Book @auth {
                    title: String!
                }
                input Filter {
                    term: String @auth
                }
                enum Kind {
                    ONE @auth
                }
            """))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    static class Api {
        @Query
        String secret(Boolean flag) {
            return "top-secret"
        }
    }

    @Singleton
    @Requires(property = "spec.wire", value = "true")
    static class AuthConfigurer implements RuntimeWiringConfigurer {
        @Override
        void configure(RuntimeWiring.Builder wiring) {
            wiring.directive("auth", new SchemaDirectiveWiring() {
                @Override
                GraphQLFieldDefinition onField(SchemaDirectiveWiringEnvironment<GraphQLFieldDefinition> env) {
                    DataFetcher<?> original = env.getFieldDataFetcher()
                    env.setFieldDataFetcher({ dfe ->
                        def value = original.get(dfe)
                        value instanceof CompletionStage<?> stage ? stage.thenApply { "WIRED:" + it } : "WIRED:" + value
                    } as DataFetcher<?>)
                    return env.getElement()
                }
            })
        }
    }

    @Singleton
    @Requires(property = "spec.global-wiring", value = "true")
    static class GlobalWiringConfigurer implements RuntimeWiringConfigurer {
        @Override
        void configure(RuntimeWiring.Builder wiring) {
            wiring.directiveWiring(new SchemaDirectiveWiring() {})
        }
    }

    @Singleton
    @Requires(property = "spec.schema-factory", value = "true")
    static class CustomSchemaFactory implements ExecutableSchemaFactory {
        @Override
        graphql.schema.GraphQLSchema build(TypeDefinitionRegistry registry, RuntimeWiring wiring) {
            return new SchemaGenerator().makeExecutableSchema(registry, wiring)
        }
    }
}
