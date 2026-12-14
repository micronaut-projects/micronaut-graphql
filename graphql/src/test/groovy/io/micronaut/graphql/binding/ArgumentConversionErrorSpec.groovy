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
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import jakarta.inject.Singleton
import org.jspecify.annotations.Nullable
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

class ArgumentConversionErrorSpec extends Specification {

    static final String SPEC = "ArgumentConversionErrorSpec"
    static final String VALID = "5b8f3c1e-6a9e-4c55-9d2f-0c1f7c7e9a10"

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])

    void "a value that cannot be converted to the parameter's type is a client error naming the argument"() {
        when:
        ExecutionResult result = execute(query)

        then:
        result.errors.size() == 1
        def error = result.errors[0].toSpecification()
        error.message == "Invalid value for " + location + ": expected " + expected
        // not an INTERNAL_ERROR, which is logged with its stack trace
        error.extensions.classification == "BAD_REQUEST"
        error.extensions.argument == location
        error.extensions.expectedType == expected
        error.path == [field]

        where:
        query                                                                     | field    | location                | expected
        '{ byId(id: "nope") }'                                                    | "byId"   | "id"                    | "UUID"
        '{ shade(name: "PURPLE") }'                                               | "shade"  | "name"                  | "Shade"
        '{ count(n: "many") }'                                                    | "count"  | "n"                     | "Integer"
        '{ nested(input: {id: "nope"}) }'                                         | "nested" | "input.id"              | "UUID"
        """{ nested(input: {id: "$VALID", children: [{id: "$VALID"}, {id: "x"}]}) }""" | "nested" | "input.children[1].id" | "UUID"
        """{ ids(ids: ["$VALID", "nope"]) }"""                                    | "ids"    | "ids[1]"                | "UUID"
    }

    void "values that convert still bind"() {
        when:
        ExecutionResult result = execute("""{
            byId(id: "$VALID")
            shade(name: "DARK")
            count(n: "3")
            nested(input: {id: "$VALID", children: [{id: "$VALID"}]})
            ids(ids: ["$VALID", "$VALID"])
        }""")

        then:
        result.errors.isEmpty()
        result.getData() == [byId: VALID, shade: "DARK", count: 3, nested: VALID + ":1", ids: 2]
    }

    private ExecutionResult execute(String query) {
        context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder(query).build()).toCompletableFuture().join()
    }

    static enum Shade {
        LIGHT, DARK
    }

    @Introspected
    static record ThingInput(UUID id, @Nullable List<ThingInput> children) {
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Schema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                type Query {
                    byId(id: ID!): String
                    shade(name: String!): String
                    count(n: String!): Int
                    nested(input: ThingInput!): String
                    ids(ids: [ID!]!): Int
                }
                input ThingInput { id: ID!, children: [ThingInput!] }
            """))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    static class Api {
        @Query
        String byId(UUID id) {
            return id.toString()
        }

        @Query
        String shade(Shade name) {
            return name.name()
        }

        @Query
        Integer count(Integer n) {
            return n
        }

        @Query
        String nested(ThingInput input) {
            return input.id().toString() + ":" + (input.children()?.size() ?: 0)
        }

        @Query
        Integer ids(List<UUID> ids) {
            return ids.size()
        }
    }
}
