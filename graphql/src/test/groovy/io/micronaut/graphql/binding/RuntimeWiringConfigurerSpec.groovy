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

import graphql.ExecutionResult
import graphql.GraphQL
import graphql.GraphQLContext
import graphql.execution.CoercedVariables
import graphql.language.Value
import graphql.schema.Coercing
import graphql.schema.GraphQLScalarType
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.GraphQLUploadScalar
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import jakarta.inject.Singleton
import spock.lang.Specification

import java.time.LocalDate

/**
 * What a configurer wires replaces what the annotated methods and the schema give by default.
 */
class RuntimeWiringConfigurerSpec extends Specification {

    static final String SPEC = "RuntimeWiringConfigurerSpec"
    static final String QUERY = '{ published name item { __typename } }'

    void "the scalars that the module provides, the annotated methods and the names of the classes give the wiring by default"() {
        given:
        ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])

        expect:
        execute(context).getData() == [published: "1965-08-01", name: "method", item: [__typename: "Book"]]
        context.getBean(GraphQL).graphQLSchema.getType("Upload").coercing.is(GraphQLUploadScalar.UPLOAD.coercing)

        cleanup:
        context.close()
    }

    void "a configurer replaces a scalar that the module provides, a data fetcher and a type resolver"() {
        given:
        ApplicationContext context = ApplicationContext.run(["spec.name": SPEC, "spec.replace": true])

        expect:
        execute(context).getData() == [published: "in 1965", name: "configurer", item: [__typename: "Film"]]
        context.getBean(GraphQL).graphQLSchema.getType("Upload").coercing.is(Replacing.UPLOAD.coercing)

        cleanup:
        context.close()
    }

    private static ExecutionResult execute(ApplicationContext context) {
        ExecutionResult result = context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder(QUERY).build()).toCompletableFuture().join()
        assert result.errors.empty
        return result
    }

    @Introspected
    static class Book {
        String title = "Dune"
    }

    @Singleton
    @Requires(property = "spec.name", value = "RuntimeWiringConfigurerSpec")
    static class Schema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse('''
                scalar Date
                scalar Upload
                type Query { published(cover: Upload): Date!, name: String!, item: Item! }
                interface Item { title: String }
                type Book implements Item { title: String }
                type Film implements Item { title: String }
                '''))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = "RuntimeWiringConfigurerSpec")
    static class Api {
        @Query
        LocalDate published() {
            return LocalDate.of(1965, 8, 1)
        }

        @Query
        String name() {
            return "method"
        }

        @Query
        Object item() {
            return new Book()
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "RuntimeWiringConfigurerSpec")
    @Requires(property = "spec.replace", value = "true")
    static class Replacing implements RuntimeWiringConfigurer {

        static final GraphQLScalarType UPLOAD = scalar("Upload")

        @Override
        void configure(RuntimeWiring.Builder builder) {
            builder.scalar(scalar("Date"))
                    .scalar(UPLOAD)
                    .type(TypeRuntimeWiring.newTypeWiring("Query").dataFetcher("name", { "configurer" }))
                    .type(TypeRuntimeWiring.newTypeWiring("Item").typeResolver { it.schema.getObjectType("Film") })
        }

        private static GraphQLScalarType scalar(String name) {
            return GraphQLScalarType.newScalar().name(name).coercing(new Coercing<Object, String>() {
                @Override
                String serialize(Object value, GraphQLContext context, Locale locale) {
                    return "in " + (value as LocalDate).year
                }

                @Override
                Object parseValue(Object input, GraphQLContext context, Locale locale) {
                    return input
                }

                @Override
                Object parseLiteral(Value<?> input, CoercedVariables variables, GraphQLContext context, Locale locale) {
                    return input
                }
            }).build()
        }
    }
}
