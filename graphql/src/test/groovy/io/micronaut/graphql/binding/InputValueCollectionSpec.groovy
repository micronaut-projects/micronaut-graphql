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
import io.micronaut.core.convert.ConversionService
import io.micronaut.core.type.Argument
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.InputValue
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import jakarta.inject.Singleton
import org.jspecify.annotations.Nullable
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

class InputValueCollectionSpec extends Specification {

    static final String SPEC = "InputValueCollectionSpec"

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])

    @Shared
    InputConverter converter = new InputConverter(ConversionService.SHARED)

    void "each element of a List<InputValue<T>> is a value or an explicit null"() {
        given:
        def target = Argument.listOf(Argument.of(InputValue, Integer))

        expect:
        converter.convert(true, ["1", null, 3], target) == [InputValue.of(1), InputValue.of(null), InputValue.of(3)]
        converter.convert(true, null, target) == null
    }

    void "each element of an array of optional ints in a list is a value or empty"() {
        when:
        List<OptionalInt[]> rows = (List<OptionalInt[]>) converter.convert(true, [[1, null], []], Argument.listOf(OptionalInt[]))

        then:
        rows*.toList() == [[OptionalInt.of(1), OptionalInt.empty()], []]
    }

    void "an InputValue<List<T>> tells an omitted list from null and from a value"() {
        given:
        def target = Argument.of(InputValue, Argument.listOf(Integer))

        expect:
        converter.convert(false, null, target) == InputValue.omitted()
        converter.convert(true, null, target) == InputValue.of(null)
        converter.convert(true, ["1", null], target) == InputValue.of([1, null])
    }

    void "input fields of both shapes are bound"() {
        when:
        Lists lists = (Lists) converter.convert([elements: [1, null], whole: ["2"]], Argument.of(Lists))
        Lists omitted = (Lists) converter.convert([:], Argument.of(Lists))
        Lists nulls = (Lists) converter.convert([elements: null, whole: null], Argument.of(Lists))

        then:
        lists.elements() == [InputValue.of(1), InputValue.of(null)]
        lists.whole() == InputValue.of([2])
        omitted.elements() == null
        omitted.whole() == InputValue.omitted()
        nulls.elements() == null
        nulls.whole() == InputValue.of(null)
    }

    void "arguments and input fields of both shapes bind in a query"() {
        when:
        ExecutionResult result = context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder("""{
            elements(values: [1, null, 3])
            omittedWhole: whole
            nullWhole: whole(values: null)
            whole(values: [4, null])
            fields(lists: {elements: [null, 5]})
            nullFields: fields(lists: {whole: null})
        }""").build()).toCompletableFuture().join()

        then:
        result.errors.isEmpty()
        result.getData() == [
                elements    : "1,null,3",
                omittedWhole: "omitted",
                nullWhole   : "null",
                whole       : "4,null",
                fields      : "null,5/omitted",
                nullFields  : "-/null"
        ]
    }

    static String describeElements(@Nullable List<InputValue<Integer>> values) {
        values == null ? "-" : values.collect { it.isNull() ? "null" : String.valueOf(it.get()) }.join(",")
    }

    static String describeWhole(InputValue<List<Integer>> value) {
        value.isOmitted() ? "omitted" : value.isNull() ? "null" : value.get().join(",")
    }

    @Introspected
    static record Lists(@Nullable List<InputValue<Integer>> elements, InputValue<List<Integer>> whole) {
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Schema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                type Query {
                    elements(values: [Int]!): String
                    whole(values: [Int]): String
                    fields(lists: Lists!): String
                }
                input Lists { elements: [Int], whole: [Int] }
            """))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    static class Api {
        @Query
        String elements(List<InputValue<Integer>> values) {
            return describeElements(values)
        }

        @Query
        String whole(InputValue<List<Integer>> values) {
            return describeWhole(values)
        }

        @Query
        String fields(Lists lists) {
            return describeElements(lists.elements()) + "/" + describeWhole(lists.whole())
        }
    }
}
