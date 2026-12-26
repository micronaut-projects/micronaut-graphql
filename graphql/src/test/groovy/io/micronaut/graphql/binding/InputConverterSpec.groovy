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

import graphql.GraphqlErrorException
import graphql.Scalars
import graphql.schema.GraphQLInputObjectField
import graphql.schema.GraphQLInputObjectType
import graphql.schema.GraphQLInputType
import graphql.schema.GraphQLList
import graphql.schema.GraphQLNonNull
import io.micronaut.core.annotation.Creator
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.convert.ConversionService
import io.micronaut.core.convert.format.Format
import io.micronaut.core.type.Argument
import io.micronaut.graphql.GraphQLErrorType
import io.micronaut.graphql.InputValue
import io.micronaut.graphql.annotation.GraphQLIgnore
import io.micronaut.graphql.annotation.GraphQLInputDefault
import io.micronaut.graphql.annotation.GraphQLName
import org.jspecify.annotations.Nullable
import spock.lang.Shared
import spock.lang.Specification

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZonedDateTime

class InputConverterSpec extends Specification {

    static final OffsetDateTime DATE_TIME = OffsetDateTime.parse("2026-12-11T10:15:30+01:00")
    static final BigInteger TOO_LARGE = 2G ** 64 + 1

    @Shared
    InputConverter converter = new InputConverter(ConversionService.SHARED)

    void "#value converts to #expected for a #target.typeName"() {
        expect:
        converter.convert(true, value, target) == expected
        converter.convert(value, target) == expected

        where:
        target                                                        | value | expected
        Argument.of(Optional, Integer)                                | "7"   | Optional.of(7)
        Argument.of(Optional, Integer)                                | null  | Optional.empty()
        Argument.of(Optional, Argument.listOf(Integer))               | ["7"] | Optional.of([7])
        Argument.of(OptionalInt)                                      | "7"   | OptionalInt.of(7)
        Argument.of(OptionalInt)                                      | null  | OptionalInt.empty()
        Argument.of(OptionalLong)                                     | 7     | OptionalLong.of(7L)
        Argument.of(OptionalLong)                                     | null  | OptionalLong.empty()
        Argument.of(OptionalDouble)                                   | 7     | OptionalDouble.of(7d)
        Argument.of(OptionalDouble)                                   | null  | OptionalDouble.empty()
        Argument.of(InputValue, Argument.of(Optional, Integer))       | "7"   | InputValue.of(Optional.of(7))
        Argument.of(InputValue, Argument.of(Optional, Integer))       | null  | InputValue.of(Optional.empty())
        Argument.of(Shade)                                            | "DARK" | Shade.DARK
        Argument.of(Object)                                           | "any" | "any"
        Argument.of(Object)                                           | null  | null
        Argument.of(Map, String, Object)                              | [a: 1] | [a: 1]
        Argument.of(Instant)                                          | DATE_TIME | DATE_TIME.toInstant()
        Argument.of(ZonedDateTime)                                    | DATE_TIME | DATE_TIME.toZonedDateTime()
        Argument.of(OffsetDateTime)                                   | DATE_TIME | DATE_TIME
        // the scalar that MicroProfile GraphQL maps long and Long to
        Argument.of(Long)                                             | 7G    | 7L
        Argument.of(long)                                             | 7G    | 7L
        Argument.of(OptionalLong)                                     | 7G    | OptionalLong.of(7L)
        Argument.of(SortedSet, Long)                                  | [9G, 7G] | new TreeSet<>([7L, 9L])
        Argument.of(Deque, Long)                                      | [9G, 7G] | new LinkedList<>([9L, 7L])
    }

    void "a value that was omitted is told from null only by an InputValue: #target.typeName"() {
        expect:
        converter.convert(false, null, target) == expected

        where:
        target                          | expected
        Argument.of(InputValue, String) | InputValue.omitted()
        Argument.of(Optional, String)   | Optional.empty()
        Argument.of(OptionalInt)        | OptionalInt.empty()
        Argument.of(String)             | null
    }

    void "a list converts its elements into an array of #component.simpleName"() {
        when:
        Object converted = converter.convert(true, values, Argument.of(component.arrayType()))

        then:
        converted.class.componentType == component
        converted as List == expected

        where:
        component | values       | expected
        int       | ["1", 2]     | [1, 2]
        Integer   | ["1", null]  | [1, null]
        Shade     | ["LIGHT"]    | [Shade.LIGHT]
        String    | []           | []
        long[]    | [[1], ["2"]] | [[1L] as long[], [2L] as long[]]
        long      | [1G, 2G]     | [1L, 2L]
    }

    void "a list converts its elements into a #collection.simpleName"() {
        when:
        Object converted = converter.convert(true, ["3", 1, "3"], Argument.of(collection, Integer))

        then:
        collection.isInstance(converted)
        converted as List == expected

        where:
        collection    | expected
        Iterable      | [3, 1, 3]
        Collection    | [3, 1, 3]
        List          | [3, 1, 3]
        ArrayList     | [3, 1, 3]
        Set           | [3, 1]
        LinkedHashSet | [3, 1]
        HashSet       | [3, 1]
        SequencedSet  | [3, 1]
        SortedSet     | [1, 3]
        NavigableSet  | [1, 3]
        TreeSet       | [1, 3]
        LinkedList    | [3, 1, 3]
        Deque         | [3, 1, 3]
        ArrayDeque    | [3, 1, 3]
        Queue         | [3, 1, 3]
    }

    void "the elements of an array of a generic type convert to the type it was written with"() {
        when:
        GenericArrays arrays = (GenericArrays) converter.convert(
                [optionals: ["1", null], lists: [["2"], ["3", "4"]], values: ["5", null], nested: [[["6"]], []]], Argument.of(GenericArrays))

        then:
        arrays.optionals() as List == [Optional.of(1L), Optional.empty()]
        arrays.lists() as List == [[2L], [3L, 4L]]
        arrays.values() as List == [InputValue.of(5L), InputValue.of(null)]
        arrays.nested()*.toList() == [[[6L]], []]
    }

    void "a collection is one value for a scalar, and a list of elements to convert otherwise: #description"() {
        given:
        List<Object> value = ["1", "2"]

        when:
        Object converted = converter.convert(true, value, Argument.listOf(Integer), graphQLType)

        then:
        converted == expected
        converted.is(value) == (expected == value)

        where:
        description              | graphQLType                                                           | expected
        "a scalar"               | Scalars.GraphQLString                                                 | ["1", "2"]
        "a non-null scalar"      | GraphQLNonNull.nonNull(Scalars.GraphQLString)                         | ["1", "2"]
        "a list"                 | GraphQLList.list(Scalars.GraphQLString)                               | [1, 2]
        "a non-null list"        | GraphQLNonNull.nonNull(GraphQLList.list(Scalars.GraphQLString))       | [1, 2]
        "a type that is unknown" | (GraphQLInputType) null                                               | [1, 2]
    }

    void "an input object is built by its constructor: #values"() {
        when:
        Primitives primitives = (Primitives) converter.convert(values, Argument.of(Primitives))

        then: "a primitive whose field is omitted or null has the default value of its type"
        primitives == expected

        where:
        values                                                                                       | expected
        [:]                                                                                          | new Primitives(false, 0, 0L, 0d, 0f, (short) 0, (byte) 0, (char) 0)
        [b: null, i: null, l: null, d: null, f: null, s: null, y: null, c: null]                     | new Primitives(false, 0, 0L, 0d, 0f, (short) 0, (byte) 0, (char) 0)
        [b: true, i: "1", l: 2, d: 3, f: 4d, s: 5, y: 6, c: "x"]                                     | new Primitives(true, 1, 2L, 3d, 4f, (short) 5, (byte) 6, "x" as char)
    }

    void "the wrappers of a constructor's parameters tell what was sent: #values"() {
        when:
        Wrappers wrappers = (Wrappers) converter.convert(values, Argument.of(Wrappers))

        then:
        wrappers == expected

        where:
        values                   | expected
        [:]                      | new Wrappers(InputValue.omitted(), Optional.empty(), null)
        [value: null, optional: null, plain: null] | new Wrappers(InputValue.of(null), Optional.empty(), null)
        [value: "1", optional: "2", plain: "3"]    | new Wrappers(InputValue.of(1), Optional.of(2), 3)
    }

    void "an input object is built by the setters of its properties, and keeps the values of those omitted"() {
        when:
        Settings settings = (Settings) converter.convert(values, Argument.of(Settings))

        then:
        settings.size == size
        settings.colour == colour
        settings.note == note
        settings.internal == "internal"

        where:
        values                                                        || size | colour      | note
        [:]                                                           || 10   | Shade.LIGHT | InputValue.omitted()
        [size: "3", color: "DARK", note: "n", internal: "from input"] || 3    | Shade.DARK  | InputValue.of("n")
        [color: null, note: null]                                     || 10   | null        | InputValue.of(null)
        [colour: "DARK"]                                              || 10   | Shade.LIGHT | InputValue.omitted()
    }

    void "a primitive property whose field is null has the default value of its type, as a constructor parameter has"() {
        when:
        PrimitiveProperties properties = (PrimitiveProperties) converter.convert(values, Argument.of(PrimitiveProperties))

        then:
        [properties.b, properties.i, properties.l, properties.d, properties.f, properties.s, properties.y, properties.c] == expected

        where:
        values                                                                   | expected
        [b: null, i: null, l: null, d: null, f: null, s: null, y: null, c: null] | [false, 0, 0L, 0d, 0f, (short) 0, (byte) 0, (char) 0]
        [i: null, l: "2"]                                                        | [true, 0, 2L, 1d, 1f, (short) 1, (byte) 1, "a" as char]
        [:]                                                                      | [true, 1, 1L, 1d, 1f, (short) 1, (byte) 1, "a" as char]
    }

    void "a null takes the default value of the field for a primitive, or with @DefaultValue of MicroProfile GraphQL: #type.simpleName"() {
        given:
        GraphQLInputObjectType inputType = GraphQLInputObjectType.newInputObject().name("DefaultsInput")
                .field(field("size", Scalars.GraphQLInt).defaultValueProgrammatic(5))
                .field(field("count", Scalars.GraphQLInt))
                .field(field("note", Scalars.GraphQLString).defaultValueProgrammatic("from the schema"))
                .field(field("label", Scalars.GraphQLString).defaultValueProgrammatic("from the schema"))
                .build()

        when:
        def defaults = converter.convert(true, [size: null, count: null, note: null, label: null], Argument.of(type), inputType)

        then:
        [defaults.size, defaults.count, defaults.note, defaults.label] == [5, 0, null, "from the schema"]

        when: "the GraphQL type is not known"
        defaults = converter.convert([size: null, count: null, note: null, label: null], Argument.of(type))

        then:
        [defaults.size, defaults.count, defaults.note, defaults.label] == [0, 0, null, null]

        where:
        type << [DefaultProperties, DefaultParameters]
    }

    void "the elements of a list are parsed in the format of the property, whatever its type: #property"() {
        when:
        Formatted formatted = (Formatted) converter.convert([(property): value], Argument.of(Formatted))

        then:
        formatted[property] as List == expected

        where:
        property    | value                        | expected
        "days"      | ["03/02/2026", "01/02/2026"] | [LocalDate.of(2026, 2, 3), LocalDate.of(2026, 2, 1)]
        "optionals" | ["03/02/2026", null]         | [Optional.of(LocalDate.of(2026, 2, 3)), Optional.empty()]
        "lists"     | [["03/02/2026"], []]         | [[LocalDate.of(2026, 2, 3)], []]
        "sorted"    | ["03/02/2026", "01/02/2026"] | [LocalDate.of(2026, 2, 1), LocalDate.of(2026, 2, 3)]
        "latest"    | ["03/02/2026", null]         | [LocalDate.of(2026, 2, 3), null]
        "amounts"   | ["1 EUR", "2 EUR"]           | [1, 2]
    }

    void "a value that its type or format refuses gives the client the place and the reason: #location"() {
        when:
        converter.convertArgument("input", true, value, target, null, null)

        then:
        def e = thrown(GraphqlErrorException)
        e.message == "Invalid value for " + location + ": " + reason
        e.errorType == GraphQLErrorType.BAD_REQUEST
        e.extensions == [argument: location, expectedType: expected]
        e.cause != null

        where:
        target                     | value                          | location           | expected    | reason
        Argument.of(Long)          | TOO_LARGE                      | "input"            | "Long"      | "expected a 64-bit integer"
        Argument.of(long[])        | [1G, TOO_LARGE]                | "input[1]"         | "long"      | "expected a 64-bit integer"
        Argument.of(long[])        | [1G, null]                     | "input[1]"         | "long"      | "expected long"
        Argument.of(SortedSet, Long) | [TOO_LARGE]                  | "input[0]"         | "Long"      | "expected a 64-bit integer"
        Argument.of(Formatted)     | [days: ["03/02/2026", "x"]]    | "input.days[1]"    | "LocalDate" | "Text 'x' could not be parsed at index 0"
        Argument.of(Formatted)     | [sorted: ["x"]]                | "input.sorted[0]"  | "LocalDate" | "Text 'x' could not be parsed at index 0"
        Argument.of(Formatted)     | [sorted: ["03/02/2026", null]] | "input.sorted"     | "SortedSet" | "expected SortedSet"
        Argument.of(Formatted)     | [amounts: ["1 EUR", null]]     | "input.amounts[1]" | "int"       | "expected int"
        Argument.of(Formatted)     | [amounts: ["1 USD"]]           | "input.amounts[0]" | "int"       | "'1 USD' does not match the number format '0 EUR'"
    }

    void "an input field sets the property that the processor bound it to, for the input type or else for the class: #inputType"() {
        given:
        InputConverter converter = new InputConverter(ConversionService.SHARED, InputConverter.boundProperties([
                "ThemeInput|" + Settings.name + "#tone=colour",
                Settings.name + "#dimension=size",
                Settings.name + "#remark=note"]))
        GraphQLInputType type = inputType == null ? null
                : GraphQLInputObjectType.newInputObject().name(inputType).field(field("tone", Scalars.GraphQLString)).build()

        when:
        Settings settings = (Settings) converter.convert(true, values, Argument.of(Settings), type)

        then:
        settings.size == size
        settings.colour == colour
        settings.note == note

        where:
        inputType    | values                                    || size | colour      | note
        "ThemeInput" | [tone: "DARK", size: 3]                   || 3    | Shade.DARK  | InputValue.omitted()
        "OtherInput" | [dimension: 3, remark: "n"]               || 3    | Shade.LIGHT | InputValue.of("n")
        null         | [dimension: 3, color: "DARK", tone: "no"] || 3    | Shade.DARK  | InputValue.omitted()
    }

    void "a property or parameter whose name is that of a field bound to another is not set: #type.simpleName"() {
        given:
        InputConverter converter = new InputConverter(ConversionService.SHARED, InputConverter.boundProperties([type.name + "#second=first"]))

        when:
        def pair = converter.convert([second: "a"], Argument.of(type))

        then:
        pair.first == "a"
        pair.second == null

        where:
        type << [PairProperties, PairParameters]
    }

    void "the fields that modules bind to different properties, and lines that are not complete, bind none: #lines"() {
        expect:
        InputConverter.boundProperties(lines) == expected

        where:
        lines                                          | expected
        []                                             | [:]
        ["C#a=x", "C#b=y", "I|C#a=z"]                  | [C: [a: "x", b: "y"], "I|C": [a: "z"]]
        ["C#a=x", "C#a=x"]                             | [C: [a: "x"]]
        ["C#a=x", "C#a=y", "C#b=z"]                    | [C: [b: "z"]]
        ["C#a=x", "C#a=y"]                             | [:]
        ["", "C", "C#a", "C#a=", "C#=x", "#a=x", "=x"] | [:]
    }

    void "an input object is built by the static method that creates it, or by its builder: #type.simpleName"() {
        expect:
        converter.convert([name: "a"], Argument.of(type)).name == expected

        where:
        type    | expected
        Created | "created a"
        Built   | "built a"
    }

    void "the fields of a generic input object convert to the types it is bound with"() {
        expect:
        converter.convert([first: "1", rest: ["2", null], names: ["3"]], Argument.of(Page, Integer)) == new Page(1, [InputValue.of(2), InputValue.of(null)], ["3"])
    }

    void "a component of an input object that is ignored is not set from the input"() {
        expect:
        converter.convert([name: "a", owner: "b"], Argument.of(Ignoring)) == new Ignoring("a", null)
    }

    void "a value that cannot be converted gives the client the place and the expected type: #location"() {
        when:
        converter.convertArgument("input", true, value, target, null, null)

        then:
        def e = thrown(GraphqlErrorException)
        e.message == "Invalid value for " + location + ": expected " + expected
        e.errorType == GraphQLErrorType.BAD_REQUEST
        e.extensions == [argument: location, expectedType: expected]

        where:
        target                                              | value                    | location        | expected
        Argument.of(Shade)                                  | "PURPLE"                 | "input"         | "Shade"
        Argument.of(int[])                                  | [1, "x"]                 | "input[1]"      | "int"
        Argument.setOf(Shade)                               | ["PURPLE"]               | "input[0]"      | "Shade"
        // a primitive array has no null, and a sorted set neither null nor a value without an order
        Argument.of(int[])                                  | [1, null]                | "input[1]"      | "int"
        Argument.of(boolean[][])                            | [[true], [false, null]]  | "input[1][1]"   | "boolean"
        Argument.of(SortedSet, Integer)                     | [1, null]                | "input"         | "SortedSet"
        Argument.of(NavigableSet, Wrappers)                 | [[value: 1]]             | "input"         | "NavigableSet"
        Argument.of(TreeSet, Wrappers)                      | [[value: 1]]             | "input"         | "TreeSet"
        Argument.of(Optional, Argument.listOf(Integer))     | [1, 2, "x"]              | "input[2]"      | "Integer"
        Argument.of(OptionalInt)                            | "x"                      | "input"         | "int"
        Argument.of(Settings)                               | [size: "x"]              | "input.size"    | "int"
        Argument.of(Settings)                               | [color: "PURPLE"]        | "input.color"   | "Shade"
        Argument.of(Wrappers)                               | [value: "x"]             | "input.value"   | "Integer"
    }

    void "a number that its Java type cannot hold is refused: #value for #target"() {
        when:
        converter.convertArgument("input", true, value, target, null, null)

        then:
        def e = thrown(GraphqlErrorException)
        e.message == "Invalid value for " + location + ": expected " + expected
        e.errorType == GraphQLErrorType.BAD_REQUEST
        e.extensions == [argument: location, expectedType: expected]

        where:
        target                                              | value                           | location         | expected
        // out of the range of the type
        Argument.of(byte)                                   | 300                             | "input"          | "byte"
        Argument.of(Byte)                                   | -129                            | "input"          | "Byte"
        Argument.of(short)                                  | 40000                           | "input"          | "short"
        Argument.of(Short)                                  | -32769                          | "input"          | "Short"
        Argument.of(int)                                    | 2147483648L                     | "input"          | "int"
        Argument.of(Integer)                                | -2147483649G                    | "input"          | "Integer"
        Argument.of(long)                                   | 9223372036854775808.0G          | "input"          | "long"
        Argument.of(Long)                                   | 9223372036854775808d            | "input"          | "Long"
        Argument.of(Long)                                   | new BigDecimal("1e1000000000")  | "input"          | "Long"
        // a fraction for an integer
        Argument.of(byte)                                   | 1.5d                            | "input"          | "byte"
        Argument.of(Short)                                  | 1.5f                            | "input"          | "Short"
        Argument.of(int)                                    | 1.5d                            | "input"          | "int"
        Argument.of(Long)                                   | 1.5G                            | "input"          | "Long"
        Argument.of(BigInteger)                             | 1.5d                            | "input"          | "BigInteger"
        Argument.of(BigInteger)                             | 1.5G                            | "input"          | "BigInteger"
        // a finite number that would become infinite, also when it is a string
        Argument.of(float)                                  | 1e300d                          | "input"          | "float"
        Argument.of(Float)                                  | new BigDecimal("-1e39")         | "input"          | "Float"
        Argument.of(double)                                 | new BigDecimal("1e400")         | "input"          | "double"
        Argument.of(Float)                                  | 10G ** 39                       | "input"          | "Float"
        Argument.of(Float)                                  | "1e300"                         | "input"          | "Float"
        Argument.of(double)                                 | "-1e400"                        | "input"          | "double"
        // no integer
        Argument.of(int)                                    | Double.NaN                      | "input"          | "int"
        Argument.of(Long)                                   | Double.POSITIVE_INFINITY        | "input"          | "Long"
        Argument.of(BigInteger)                             | Float.NEGATIVE_INFINITY         | "input"          | "BigInteger"
        // within another value
        Argument.listOf(Byte)                               | [1, 300]                        | "input[1]"       | "Byte"
        Argument.of(short[])                                | [1, 40000]                      | "input[1]"       | "short"
        Argument.of(byte[][])                               | [[1], [2, 300]]                 | "input[1][1]"    | "byte"
        Argument.of(Optional, Byte)                         | 300                             | "input"          | "Byte"
        Argument.of(OptionalInt)                            | 2147483648L                     | "input"          | "int"
        Argument.of(OptionalLong)                           | 1.5d                            | "input"          | "long"
        Argument.of(OptionalDouble)                         | new BigDecimal("1e400")         | "input"          | "double"
        Argument.of(InputValue, Short)                      | 40000                           | "input"          | "Short"
        Argument.of(Primitives)                             | [y: 300]                        | "input.y"        | "byte"
        Argument.of(PrimitiveProperties)                    | [s: 40000]                      | "input.s"        | "short"
        Argument.of(Page, Byte)                             | [first: 1, rest: [2, 300]]      | "input.rest[1]"  | "Byte"
    }

    void "a BigInteger has no more digits than the limit, and a number that has is refused at once: #value"() {
        when:
        long start = System.nanoTime()
        converter.convertArgument("input", true, value, Argument.of(BigInteger), null, null)

        then:
        def e = thrown(GraphqlErrorException)
        e.message == "Invalid value for input: expected BigInteger"
        e.errorType == GraphQLErrorType.BAD_REQUEST
        // a slow machine takes far less, and writing out the digits of the largest far more
        Duration.ofNanos(System.nanoTime() - start) < Duration.ofSeconds(5)

        where:
        value << [new BigDecimal("1e1000"), new BigDecimal("-1.5e1000"), new BigDecimal("1e100000000")]
    }

    void "an integer of many digits converts to a BigDecimal at once"() {
        given:
        BigInteger value = 10G ** 1_000_000

        when:
        long start = System.nanoTime()
        Object converted = converter.convert(value, Argument.of(BigDecimal))

        then:
        Duration.ofNanos(System.nanoTime() - start) < Duration.ofSeconds(5)
        ((BigDecimal) converted).unscaledValue() == value
        ((BigDecimal) converted).scale() == 0
    }

    void "a number that its Java type can hold converts: #value for #target"() {
        when:
        Object converted = converter.convert(value, target)

        then:
        converted == expected
        converted.class == expected.class

        where:
        target                  | value                          | expected
        Argument.of(byte)       | 127                            | (byte) 127
        Argument.of(Byte)       | -128L                          | (byte) -128
        Argument.of(short)      | 32767                          | (short) 32767
        Argument.of(Short)      | -32768.0G                      | (short) -32768
        Argument.of(int)        | 2147483647L                    | 2147483647
        Argument.of(int)        | 3.0d                           | 3
        Argument.of(long)       | 7                              | 7L
        Argument.of(Long)       | -9223372036854775808G          | -9223372036854775808L
        Argument.of(Long)       | -9223372036854775808d          | -9223372036854775808L
        Argument.of(Long)       | 1e3G                           | 1000L
        Argument.of(BigInteger) | 7                              | 7G
        Argument.of(BigInteger) | 1e3G                           | 1000G
        // more than a long has
        Argument.of(BigInteger) | 36893488147419103232d          | 36893488147419103232G
        Argument.of(BigInteger) | new BigDecimal("1e999")        | 10G ** 999
        Argument.of(BigInteger) | Double.MAX_VALUE               | new BigDecimal(Double.MAX_VALUE).toBigIntegerExact()
        Argument.of(BigDecimal) | 1.5d                           | 1.5G
        Argument.of(BigDecimal) | 7G                             | 7.0G.setScale(0)
        // a loss of precision, down to zero, is that of the type
        Argument.of(float)      | 0.1d                           | 0.1f
        Argument.of(Float)      | 1e-300d                        | 0f
        Argument.of(double)     | 9007199254740993L              | 9007199254740992d
        Argument.of(Double)     | new BigDecimal("0.1")          | 0.1d
        // an infinity that was given
        Argument.of(Float)      | Double.NEGATIVE_INFINITY       | Float.NEGATIVE_INFINITY
        Argument.of(float)      | Double.NaN                     | Float.NaN
        Argument.of(Double)     | "Infinity"                     | Double.POSITIVE_INFINITY
        Argument.of(Float)      | " -Infinity "                  | Float.NEGATIVE_INFINITY
        Argument.of(Double)     | "NaN"                          | Double.NaN
    }

    void "a value of the type is given as it is"() {
        given:
        Object value = 1000

        expect:
        converter.convert(value, target).is(value)

        where:
        target << [Argument.of(int), Argument.of(Integer), Argument.of(Number)]
    }

    void "a value converted outside an argument fails with the error of the conversion"() {
        when:
        convert.call(converter)

        then:
        def e = thrown(RuntimeException)
        !(e instanceof GraphqlErrorException)
        e.message.contains("PURPLE")

        where:
        convert << [
                { InputConverter it -> it.convert("PURPLE", Argument.of(Shade)) },
                { InputConverter it -> it.convert(true, "PURPLE", Argument.of(Shade)) },
                { InputConverter it -> it.convert(true, "PURPLE", Argument.of(Shade), Scalars.GraphQLString) }
        ]
    }

    void "a list nested deeper than the limit is refused"() {
        given:
        Object value = "leaf"
        Argument<?> target = Argument.of(String)
        (InputConverter.MAX_DEPTH + 1).times {
            value = [value]
            target = Argument.listOf(target)
        }

        when:
        converter.convert(value, target)

        then:
        def e = thrown(GraphqlErrorException)
        e.message == "Input nesting exceeds the maximum depth of 64"
        e.errorType == GraphQLErrorType.BAD_REQUEST

        when: "a list nested as deep as the limit is converted"
        Object converted = converter.convert(((List<?>) value).first, target.firstTypeVariable.get())

        then:
        converted.toString() == "[" * 64 + "leaf" + "]" * 64
    }

    void "an input class without an introspection fails, and names the class"() {
        when:
        converter.convert([name: "a"], Argument.of(NotIntrospected))

        then:
        def e = thrown(IllegalStateException)
        e.message == "The input type " + NotIntrospected.name + " has no bean introspection. Annotate it with @Introspected or @Serdeable"
    }

    private static GraphQLInputObjectField.Builder field(String name, GraphQLInputType type) {
        return GraphQLInputObjectField.newInputObjectField().name(name).type(type)
    }

    static enum Shade {
        LIGHT, DARK
    }

    @Introspected
    static record Primitives(boolean b, int i, long l, double d, float f, short s, byte y, char c) {
    }

    @Introspected
    static record Wrappers(InputValue<Integer> value, Optional<Integer> optional, @Nullable Integer plain) {
    }

    @Introspected
    static record GenericArrays(Optional<Long>[] optionals, List<Long>[] lists, InputValue<Long>[] values, List<Long>[][] nested) {
    }

    @Introspected
    static class PrimitiveProperties {
        boolean b = true
        int i = 1
        long l = 1
        double d = 1
        float f = 1
        short s = 1
        byte y = 1
        char c = 'a'
    }

    @Introspected
    static class DefaultProperties {
        int size = 10
        int count = 10
        @Nullable String note = "initial"
        @GraphQLInputDefault('"from the schema"')
        @Nullable String label = "initial"
    }

    @Introspected
    static class DefaultParameters {
        final int size
        final int count
        final @Nullable String note
        final @Nullable String label

        DefaultParameters(int size, int count, @Nullable String note, @GraphQLInputDefault('"from the schema"') @Nullable String label) {
            this.size = size
            this.count = count
            this.note = note
            this.label = label
        }
    }

    @Introspected
    static class Formatted {
        @Format("dd/MM/yyyy")
        LocalDate[] days
        @Format("dd/MM/yyyy")
        Optional<LocalDate>[] optionals
        @Format("dd/MM/yyyy")
        List<LocalDate>[] lists
        @Format("dd/MM/yyyy")
        SortedSet<LocalDate> sorted
        @Format("dd/MM/yyyy")
        Deque<LocalDate> latest
        @Format("0 EUR")
        int[] amounts
    }

    @Introspected
    static class PairProperties {
        @Nullable String first
        @Nullable String second
    }

    @Introspected
    static class PairParameters {
        final @Nullable String first
        final @Nullable String second

        PairParameters(@Nullable String first, @Nullable String second) {
            this.first = first
            this.second = second
        }
    }

    @Introspected
    static record Ignoring(String name, @GraphQLIgnore @Nullable String owner) {
    }

    @Introspected
    static record Page<T>(T first, List<InputValue<T>> rest, List<String> names) {
    }

    @Introspected
    static class Settings {
        int size = 10
        @GraphQLName("color")
        @Nullable Shade colour = Shade.LIGHT
        InputValue<String> note
        @GraphQLIgnore
        String internal = "internal"
    }

    @Introspected
    static class Created {
        final String name

        private Created(String name) {
            this.name = name
        }

        @Creator
        static Created of(String name) {
            return new Created("created " + name)
        }
    }

    @Introspected(builder = @Introspected.IntrospectionBuilder(builderMethod = "builder", creatorMethod = "build"))
    static class Built {
        final String name

        private Built(String name) {
            this.name = name
        }

        static Builder builder() {
            return new Builder()
        }

        static class Builder {
            private String name

            Builder name(String name) {
                this.name = name
                return this
            }

            Built build() {
                return new Built("built " + name)
            }
        }
    }

    static class NotIntrospected {
        String name
    }
}
