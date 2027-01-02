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
import graphql.GraphQLContext
import graphql.execution.CoercedVariables
import graphql.language.StringValue
import graphql.language.Value
import graphql.schema.Coercing
import graphql.schema.GraphQLScalarType
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Specification

/**
 * A {@link RuntimeWiringConfigurer} that wires a scalar of the name of a built-in one replaces it.
 */
class BuiltInScalarOverrideSpec extends Specification {

    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(["spec.name": BuiltInScalarOverrideSpec.simpleName])

    void "a configurer that wires a scalar named as a built-in scalar replaces it"() {
        when:
        ExecutionResult result = context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder('{ twice(value: "21") }').build())
                .toCompletableFuture().join()

        then:
        result.errors.empty
        result.getData() == [twice: "#42"]
    }

    @Singleton
    @Requires(property = "spec.name", value = "BuiltInScalarOverrideSpec")
    static class LongSchema implements TypeDefinitionRegistryConfigurer, RuntimeWiringConfigurer {

        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse('''
                scalar Long
                type Query {
                    twice(value: Long!): Long!
                }
                '''))
        }

        @Override
        void configure(RuntimeWiring.Builder builder) {
            // a Long written and read as a string, where the built-in Long is a number
            builder.scalar(GraphQLScalarType.newScalar().name("Long").coercing(new Coercing<Long, String>() {
                @Override
                String serialize(Object value, GraphQLContext context, Locale locale) {
                    return "#" + value
                }

                @Override
                Long parseValue(Object input, GraphQLContext context, Locale locale) {
                    return Long.parseLong(input.toString())
                }

                @Override
                Long parseLiteral(Value<?> input, CoercedVariables variables, GraphQLContext context, Locale locale) {
                    return Long.parseLong(((StringValue) input).value)
                }
            }).build())
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = "BuiltInScalarOverrideSpec")
    static class LongApi {

        @Query
        long twice(long value) {
            return value * 2
        }
    }
}
