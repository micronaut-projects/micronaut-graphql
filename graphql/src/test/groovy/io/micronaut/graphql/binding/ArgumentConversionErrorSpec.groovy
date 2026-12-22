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
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Source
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

    void "a number that its Java type cannot hold is a client error naming the argument: #query"() {
        when:
        ExecutionResult result = execute(query, [n: 300, x: 1e300d])

        then:
        result.errors*.message == ["Invalid value for " + location + ": expected " + expected]
        result.errors[0].toSpecification().extensions == [classification: "BAD_REQUEST", argument: location, expectedType: expected]
        result.errors[0].path == path

        where:
        query                                                      | path                  | location    | expected
        '{ b(v: 300) }'                                            | ["b"]                 | "v"         | "byte"
        'query($n: Int!) { b(v: $n) }'                             | ["b"]                 | "v"         | "byte"
        '{ s(v: 40000) }'                                          | ["s"]                 | "v"         | "Short"
        '{ f(v: 1e300) }'                                          | ["f"]                 | "v"         | "float"
        'query($x: Float!) { f(v: $x) }'                           | ["f"]                 | "v"         | "float"
        '{ whole(v: 1.5) }'                                        | ["whole"]             | "v"         | "BigInteger"
        '{ list(v: [1, 300]) }'                                    | ["list"]              | "v[1]"      | "Byte"
        '{ size(input: {width: 1, height: 40000}) }'               | ["size"]              | "input.height" | "short"
        'query($n: Int!) { size(input: {width: $n, height: 1}) }'  | ["size"]              | "input.width" | "Byte"
        '{ things { label(size: 300) } }'                          | ["things", 0, "label"] | "size"     | "byte"
    }

    void "values that convert still bind"() {
        when:
        ExecutionResult result = execute("""{
            byId(id: "$VALID")
            shade(name: "DARK")
            count(n: "3")
            nested(input: {id: "$VALID", children: [{id: "$VALID"}]})
            ids(ids: ["$VALID", "$VALID"])
            b(v: -128)
            s(v: 32767)
            f(v: 0.1)
            whole(v: 2.0)
            list(v: [1, 127])
            size(input: {width: 1, height: 2})
            things { label(size: 3) }
        }""")

        then:
        result.errors.isEmpty()
        result.getData() == [byId: VALID, shade: "DARK", count: 3, nested: VALID + ":1", ids: 2, b: "-128", s: "32767", f: "0.1",
                             whole: "2", list: "[1, 127]", size: "1x2", things: [[label: "a3"]]]
    }

    private ExecutionResult execute(String query, Map<String, Object> variables = [:]) {
        context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder(query).variables(variables).build()).toCompletableFuture().join()
    }

    static enum Shade {
        LIGHT, DARK
    }

    @Introspected
    static record ThingInput(UUID id, @Nullable List<ThingInput> children) {
    }

    @Introspected
    static record SizeInput(Byte width, short height) {
    }

    @Introspected
    static record Thing(String name) {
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
                    b(v: Int!): String
                    s(v: Int): String
                    f(v: Float!): String
                    whole(v: Float!): String
                    list(v: [Int!]!): String
                    size(input: SizeInput!): String
                    things: [Thing!]!
                }
                type Thing { name: String!, label(size: Int!): String }
                input SizeInput { width: Int!, height: Int! }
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

        @Query
        String b(byte v) {
            return v as String
        }

        @Query
        String s(@Nullable Short v) {
            return v as String
        }

        @Query
        String f(float v) {
            return v as String
        }

        @Query
        String whole(BigInteger v) {
            return v as String
        }

        @Query
        String list(List<Byte> v) {
            return v as String
        }

        @Query
        String size(SizeInput input) {
            return input.width() + "x" + input.height()
        }

        @Query
        List<Thing> things() {
            return [new Thing("a")]
        }

        @Field
        String label(@Source Thing thing, byte size) {
            return thing.name() + size
        }
    }
}
