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
import graphql.schema.CoercingParseLiteralException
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
 * A value whose GraphQL type is a scalar is bound as its coercer gives it, even a collection,
 * while the elements of a GraphQL list are converted.
 */
class ScalarCollectionSpec extends Specification {

    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(["spec.name": ScalarCollectionSpec.simpleName])

    void "a set that a scalar's coercer gives is the value the resolver gets, and the elements of a list are converted"() {
        when:
        ExecutionResult result = context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder('''
            {
                tagged: hasTag(tags: "ABC,def", probe: "abc")
                untagged: hasTag(tags: "ABC,def", probe: "xyz")
                total(ids: ["1", "2", "39"])
            }
            ''').build()).toCompletableFuture().join()

        then: "the case-insensitive set of the coercer finds a tag in another case"
        result.errors.empty
        result.getData() == [tagged: true, untagged: false, total: 42]
    }

    @Singleton
    @Requires(property = "spec.name", value = "ScalarCollectionSpec")
    static class TagsSchema implements TypeDefinitionRegistryConfigurer, RuntimeWiringConfigurer {

        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse('''
                scalar Tags
                type Query {
                    hasTag(tags: Tags!, probe: String!): Boolean!
                    total(ids: [ID!]!): Int!
                }
                '''))
        }

        @Override
        void configure(RuntimeWiring.Builder builder) {
            builder.scalar(GraphQLScalarType.newScalar().name("Tags").coercing(new Coercing<Set<String>, String>() {
                @Override
                String serialize(Object value, GraphQLContext context, Locale locale) {
                    return String.join(",", (Set<String>) value)
                }

                @Override
                Set<String> parseValue(Object input, GraphQLContext context, Locale locale) {
                    return tags(input.toString())
                }

                @Override
                Set<String> parseLiteral(Value<?> input, CoercedVariables variables, GraphQLContext context, Locale locale) {
                    if (input instanceof StringValue text) {
                        return tags(text.value)
                    }
                    throw new CoercingParseLiteralException("Tags are a string")
                }
            }).build())
        }

        private static Set<String> tags(String text) {
            Set<String> tags = new TreeSet<>(String.CASE_INSENSITIVE_ORDER)
            tags.addAll(text.split(","))
            return tags
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = "ScalarCollectionSpec")
    static class TagsApi {

        @Query
        boolean hasTag(Set<String> tags, String probe) {
            return tags.contains(probe)
        }

        @Query
        int total(List<Long> ids) {
            long sum = 0
            for (Long id : ids) {
                sum += id
            }
            return (int) sum
        }
    }
}
