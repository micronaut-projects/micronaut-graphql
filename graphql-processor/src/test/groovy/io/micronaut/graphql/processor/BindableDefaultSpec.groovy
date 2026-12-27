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
package io.micronaut.graphql.processor

import graphql.GraphQL
import graphql.GraphQLContext
import graphql.execution.CoercedVariables
import graphql.language.AstPrinter
import graphql.language.Value
import graphql.parser.InvalidSyntaxException
import graphql.parser.Parser
import graphql.schema.CoercingParseLiteralException
import graphql.schema.GraphQLScalarType
import graphql.schema.idl.ScalarInfo
import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.annotation.processing.test.JavaParser
import io.micronaut.context.ApplicationContext
import io.micronaut.graphql.binding.GraphQLApiFactory
import io.micronaut.graphql.binding.GraphQLSchemaConfiguration.ScalarsConfiguration
import io.micronaut.inject.ast.ClassElement
import spock.lang.TempDir

import javax.tools.ToolProvider
import java.nio.file.Files
import java.nio.file.Path

/**
 * The scalar that reads the {@code @Bindable(defaultValue = ...)} of an input field, in a generated
 * and in a hand-written schema, against the scalar that the application wires under that name.
 */
class BindableDefaultSpec extends AbstractTypeElementSpec {

    private static final Map<String, List<String>> NOT_RENAMED = [:]

    Map<String, String> options = [:]

    @TempDir
    Path tempDir

    void "the scalar of the schema reads the default value: #type on #scalar, #value"() {
        expect: "a schema file gives the type the scalar, and so does a generated schema if it is the scalar of the type"
        accepts(type, scalar, value, literal, generated, false)

        and: "the scalar that is wired reads it when the application starts"
        wiredReads(scalar, literal, NOT_RENAMED)

        where: "a converter of the application can make a value of another scalar one of the type"
        type                       | scalar          | value                      | generated | literal
        "java.time.LocalDate"      | "Date"          | "2020-01-31"               | true      | '"2020-01-31"'
        "java.time.LocalTime"      | "Time"          | "10:15"                    | true      | '"10:15"'
        "java.time.OffsetTime"     | "Time"          | "10:15Z"                   | true      | '"10:15Z"'
        "java.time.LocalDateTime"  | "LocalDateTime" | "2020-01-31T10:15"         | true      | '"2020-01-31T10:15"'
        "java.time.OffsetDateTime" | "DateTime"      | "2020-01-31T10:15Z"        | true      | '"2020-01-31T10:15Z"'
        "java.time.ZonedDateTime"  | "DateTime"      | "2020-01-31T10:15Z"        | true      | '"2020-01-31T10:15Z"'
        "java.time.Instant"        | "DateTime"      | "2020-01-31T10:15:00Z"     | true      | '"2020-01-31T10:15:00Z"'
        "java.time.Instant"        | "DateTime"      | "2020-01-31T10:15Z"        | true      | '"2020-01-31T10:15Z"'
        "java.time.Instant"        | "DateTime"      | "2020-01-31T10:15+01:00"   | true      | '"2020-01-31T10:15+01:00"'
        "long"                     | "Long"          | "10"                       | true      | '10'
        "java.math.BigInteger"     | "BigInteger"    | "10"                       | true      | '10'
        "java.math.BigDecimal"     | "BigDecimal"    | "1.5"                      | true      | '1.5'
        "java.time.LocalDateTime"  | "Date"          | "2020-01-31"               | false     | '"2020-01-31"'
        "java.time.Instant"        | "Date"          | "2020-01-31"               | false     | '"2020-01-31"'
        "java.time.LocalDate"      | "DateTime"      | "2020-01-31T00:00Z"        | false     | '"2020-01-31T00:00Z"'
        "java.time.LocalDate"      | "LocalDateTime" | "2020-01-31T00:00"         | false     | '"2020-01-31T00:00"'
        "java.math.BigDecimal"     | "Long"          | "10"                       | false     | '10'
        "long"                     | "BigInteger"    | "10"                       | false     | '10'
        "long"                     | "BigDecimal"    | "1e2"                      | false     | '100'
        "java.math.BigInteger"     | "BigDecimal"    | "1.50e2"                   | false     | '150'
        "java.math.BigInteger"     | "BigDecimal"    | "1e99"                     | false     | '1' + '0' * 99
        "java.math.BigInteger"     | "BigDecimal"    | "10e399"                   | false     | '"1' + '0' * 400 + '"'
        "java.math.BigInteger"     | "BigInteger"    | "9" * 101                  | true      | '"' + '9' * 101 + '"'
        "java.math.BigDecimal"     | "BigDecimal"    | "0." + "3" * 99            | true      | '"0.' + '3' * 99 + '"'
        "java.math.BigInteger"     | "Float"         | "1e200"                    | false     | '1.0E+200'
        "double"                   | "Float"         | "0." + "5" * 200           | true      | '0.5555555555555556'
        "long"                     | "Float"         | "1e2"                      | false     | '100'
        "java.math.BigDecimal"     | "BigDecimal"    | "1e2"                      | true      | '1E+2'
        "java.util.Optional<java.time.LocalDate>" | "Date" | "2020-01-31"         | true      | '"2020-01-31"'
    }

    void "the scalar that the build maps the type to reads the default value, renamed or not: #type on #scalar, #value"() {
        expect:
        accepts(type, scalar, value, literal, true, true)

        and:
        wiredReads(scalar, literal, renamed)

        where: "the application renames the scalar of the type, to a new name or that of another scalar, or leaves the scalars as they are"
        type                       | scalar          | value                  | renamed                            | literal
        "java.time.LocalDate"      | "LocalDate"     | "2020-01-31"           | [Date: ["LocalDate"]]              | '"2020-01-31"'
        "java.time.OffsetTime"     | "Clock"         | "10:15Z"               | [Time: ["Clock"]]                  | '"10:15Z"'
        "java.time.LocalDateTime"  | "Local"         | "2020-01-31T10:15"     | [LocalDateTime: ["Local"]]         | '"2020-01-31T10:15"'
        "java.time.Instant"        | "Timestamp"     | "2020-01-31T10:15:00Z" | [DateTime: ["Timestamp"]]          | '"2020-01-31T10:15:00Z"'
        "java.time.Instant"        | "Timestamp"     | "2020-01-31T10:15Z"    | [DateTime: ["Timestamp"]]          | '"2020-01-31T10:15Z"'
        "long"                     | "BigDecimal"    | "1e2"                  | [Long: ["BigDecimal"], BigDecimal: []] | '100'
        "java.lang.Long"           | "BigInt"        | "10"                   | [Long: ["BigInt"]]                 | '10'
        "java.math.BigInteger"     | "BigInt"        | "10"                   | [BigInteger: ["BigInt"]]           | '10'
        "java.math.BigDecimal"     | "Decimal"       | "1.5"                  | [BigDecimal: ["Decimal"]]          | '1.5'
        "java.time.LocalDate"      | "Time"          | "2020-01-31"           | [Date: ["Time"], Time: []]         | '"2020-01-31"'
        "java.time.LocalDate"      | "Time"          | "2020-01-31"           | [Date: ["Time"], Time: ["Clock"]]  | '"2020-01-31"'
        "java.time.LocalTime"      | "Date"          | "10:15"                | [Time: ["Date"], Date: ["Time"]]   | '"10:15"'
        "java.time.OffsetTime"     | "Date"          | "10:15Z"               | [Time: ["Date"], Date: []]         | '"10:15Z"'
        "java.time.LocalDateTime"  | "Date"          | "2020-01-31T10:15"     | [LocalDateTime: ["Date"], Date: []] | '"2020-01-31T10:15"'
        "java.time.OffsetDateTime" | "LocalDateTime" | "2020-01-31T10:15Z"    | [DateTime: ["LocalDateTime"], LocalDateTime: []] | '"2020-01-31T10:15Z"'
        "java.time.Instant"        | "Time"          | "2020-01-31T10:15:00Z" | [DateTime: ["Time"], Time: []]     | '"2020-01-31T10:15:00Z"'
        "java.time.LocalDate"      | "Long"          | "2020-01-31"           | [Date: ["Long"], Long: []]         | '"2020-01-31"'
        "java.lang.Long"           | "Date"          | "10"                   | [Long: ["Date"], Date: []]         | '10'
        "java.time.LocalDateTime"  | "Date"          | "2020-01-31"           | NOT_RENAMED                        | '"2020-01-31"'
        "java.time.LocalDate"      | "DateTime"      | "2020-01-31T00:00Z"    | NOT_RENAMED                        | '"2020-01-31T00:00Z"'
        "java.math.BigDecimal"     | "Long"          | "10"                   | NOT_RENAMED                        | '10'
        "long"                     | "BigInteger"    | "10"                   | NOT_RENAMED                        | '10'
        "long"                     | "BigDecimal"    | "10"                   | NOT_RENAMED                        | '10'
        "java.util.Optional<java.time.LocalDate>" | "Time" | "2020-01-31"     | [Date: ["Time"], Time: []]         | '"2020-01-31"'
        "InputValue<java.util.Optional<java.time.LocalDate>>" | "LocalDate" | "2020-01-31" | [Date: ["LocalDate"]] | '"2020-01-31"'
        "java.util.OptionalLong"   | "BigInt"        | "10"                   | [Long: ["BigInt"]]                 | '10'
    }

    void "an application with the scalar renamed gives the field the default value: #type on #scalar, #value"() {
        given:
        Path source = Files.writeString(tempDir.resolve("Api.java"), source(type, value))
        Path classes = Files.createDirectory(tempDir.resolve("classes"))
        String javaType = type.replaceAll(/.*<|>/, "")
        int compiled = ToolProvider.systemJavaCompiler.run(null, null, null, "-proc:full", "-d", classes.toString(),
                "-classpath", System.getProperty("java.class.path"), "-A" + SchemaFiles.MODE_OPTION + "=" + SchemaFiles.CODE_FIRST,
                "-A" + GraphQLApiVisitor.SCALARS_OPTION + "=" + javaType + "=" + scalar, source.toString())
        def loader = new URLClassLoader([classes.toUri().toURL()] as URL[], getClass().classLoader)
        ApplicationContext context = ApplicationContext.builder().classLoader(loader).properties(properties).start()

        expect:
        compiled == 0
        def result = context.getBean(GraphQL).execute("{ search(search: {}) }")
        result.errors == []
        result.data == [search: read]

        cleanup:
        context?.close()
        loader?.close()

        where:
        type                | scalar       | value               | properties                                                                                       | read
        "java.time.Instant" | "Timestamp"  | "2020-01-31T10:15Z" | ["graphql.schema.scalars.aliases.DateTime": "Timestamp"]                                         | "2020-01-31T10:15:00Z"
        "long"              | "BigDecimal" | "1e2"               | ["graphql.schema.scalars.aliases.Long": "BigDecimal", "graphql.schema.scalars.disabled": "BigDecimal"] | "100"
        "java.math.BigInteger" | "BigDecimal" | "1e400"          | ["graphql.schema.scalars.aliases.BigInteger": "BigDecimal", "graphql.schema.scalars.disabled": "BigDecimal"] | "1" + "0" * 400
        "java.math.BigInteger" | "BigDecimal" | "1e400"          | [:]                                                                                              | "1" + "0" * 400
    }

    void "a default value of a scalar of the application is written as the type has it: #type on #scalar"() {
        expect:
        accepts(type, scalar, value, literal, true, true)

        where:
        type                   | scalar  | value                                  | literal
        "java.util.UUID"       | "UUID"  | "00000000-0000-0000-0000-000000000001" | '"00000000-0000-0000-0000-000000000001"'
        "java.util.UUID"       | "Date"  | "00000000-0000-0000-0000-000000000001" | '"00000000-0000-0000-0000-000000000001"'
        "java.math.BigDecimal" | "Money" | "1.5"                                  | '1.5'
        "test.Genre"           | "Kind"  | "HISTORY"                              | 'HISTORY'
    }

    void "a default value that the scalar does not read fails the build: #type on #scalar, #value"() {
        expect: "the same for a generated and a hand-written schema"
        !wiredReads(scalar, literal, NOT_RENAMED)
        String expected = 'The default value "' + value + '" of @Bindable on value is not valid for the input field SearchInput.value of type ' + scalar + ": " + message
        refusals(type, scalar, value, literal, mapped || generated, mapped).every { it != null && it.contains(expected) }

        where:
        type                       | scalar          | value              | mapped | generated | literal              | message
        "java.time.ZonedDateTime"  | "DateTime"      | "2020-01-31T10:15+01:00[Europe/Paris]" | false | true | '"2020-01-31T10:15+01:00[Europe/Paris]"' | "not a java.time.OffsetDateTime: Text '2020-01-31T10:15+01:00[Europe/Paris]'"
        "java.time.LocalDate"      | "Date"          | "tomorrow"         | false  | true      | '"tomorrow"'         | "not a java.time.LocalDate: Text 'tomorrow'"
        "java.time.LocalDate"      | "Time"          | "2020-01-31"       | false  | false     | '"2020-01-31"'       | "not a java.time.LocalTime: Text '2020-01-31'"
        "java.time.LocalDateTime"  | "Date"          | "2020-01-31T00:00" | false  | false     | '"2020-01-31T00:00"' | "not a java.time.LocalDate: Text '2020-01-31T00:00'"
        "java.time.LocalDate"      | "Time"          | "tomorrow"         | true   | true      | '"tomorrow"'         | "not a java.time.LocalDate: Text 'tomorrow'"
        "java.time.LocalDateTime"  | "DateTime"      | "tomorrow"         | true   | true      | '"tomorrow"'         | "not a java.time.LocalDateTime: Text 'tomorrow'"
        "java.math.BigDecimal"     | "Long"          | "1.5"              | false  | false     | '1.5'                | "not an integer"
        "java.math.BigDecimal"     | "Long"          | "1.5"              | true   | true      | '1.5'                | "not an integer"
        "java.math.BigDecimal"     | "BigInteger"    | "1.5"              | true   | true      | '1.5'                | "not an integer"
        "java.lang.Long"           | "BigDecimal"    | "ten"              | true   | true      | '"ten"'              | "not a number"
        "java.lang.Long"           | "Date"          | "ten"              | true   | true      | '"ten"'              | "not an integer"
        "java.time.LocalDate"      | "Long"          | "ten"              | true   | true      | '"ten"'              | "not a java.time.LocalDate: Text 'ten'"
    }

    void "a default value out of the range of the scalar or of the type fails the build: #type on #scalar, #value"() {
        expect:
        refusals(type, scalar, value, "1", false, false).every { it != null && it.contains("of type " + scalar + ": " + message) }

        where:
        type                   | scalar       | value    | message
        "java.math.BigDecimal" | "Float"      | "1e400"  | "out of the range of the type Float"
        "java.math.BigInteger" | "Float"      | "1e400"  | "out of the range of the type Float"
        "double"               | "BigDecimal" | "1e400"  | "out of the range of a double"
        "float"                | "Float"      | "1e39"   | "out of the range of a float"
        "long"                 | "BigDecimal" | "1e19"   | "out of the range of a long"
        "long"                 | "Int"        | "3000000000" | "out of the range of the type Int"
        "java.math.BigInteger" | "Long"       | "9223372036854775808" | "out of the range of the type Long"
        "java.math.BigInteger" | "BigDecimal" | "1e1000" | "an integer of more than 1000 digits"
        "java.math.BigInteger" | "BigInteger" | "1" * 1001 | "an integer of more than 1000 digits"
        "java.math.BigDecimal" | "BigDecimal" | "0." + "3" * 1001 | "a number of more than 1000 digits, or with a larger exponent"
        "java.math.BigDecimal" | "BigDecimal" | "1e1001" | "a number of more than 1000 digits, or with a larger exponent"
        "java.math.BigDecimal" | "BigDecimal" | "1e-1001" | "a number of more than 1000 digits, or with a larger exponent"
    }

    void "the scalar reads every number that the build accepts, as the build writes it and in a schema file: #type on #scalar"() {
        given: "numbers at and beyond every limit, and the ways to write each of them"
        List<String> numbers = ["0", "-0.0", "1.50", "1e2", "100.0", "0e5000", "1e99", "1e100", "1e-99", "1e-1000", "1e-1001", "1e308", "1e309", "1e999",
                                "1e1000", "1e1001", "1e2000", "-1e-400", "3.4e38", "3.5e38"]
        numbers += [7, 15, 31, 32, 63, 64].collectMany { [2G**it - 1, 2G**it, -(2G**it), -(2G**it) - 1]*.toString() }
        numbers += [99, 100, 101, 1000, 1001].collectMany { ["7" * it, "-" + "7" * it, "0." + "7" * it, "7." + "7" * (it - 1), "7" * it + "e-5", "7" * it + ".0"] }
        ClassElement javaType = ClassElement.of(type)
        List<Map<String, List<String>>> wirings = [NOT_RENAMED]
        if (scalar == "BigDecimal" && type in ["long", "java.math.BigInteger"]) {
            // the scalar of the type under this name reads no fraction
            wirings << [(type == "long" ? "Long" : "BigInteger"): ["BigDecimal"], BigDecimal: []]
        }

        and: "a fraction for a type of integers is left to the scalar that the schema names"
        Closure<Boolean> isUnread = { String number, String literal ->
            boolean integer = new BigDecimal(number).stripTrailingZeros().scale() <= 0
            wirings.any { (!it || integer) && !wiredReads(scalar, literal, it) }
        }

        when:
        Map<String, Value> accepted = numbers.collectEntries { [it, literal(scalar, it, javaType)] }.findAll { it.value != null }
        List<String> unread = accepted.findAll { number, value -> isUnread(number, AstPrinter.printAst(value)) }*.key
        List<String> unreadInFile = accepted.collectMany { number, value ->
            BigDecimal decimal = new BigDecimal(number)
            [number, decimal.toString(), decimal.toPlainString(), decimal.stripTrailingZeros().toString(), decimal.toEngineeringString()]
                    .collectMany { [it, '"' + it + '"'] }.unique()
                    .findAll { written -> parsed(written).with { it != null && SchemaValidator.isSameDefault(value, it, scalar, javaType) } }
                    .findAll { written -> isUnread(number, written) }
        }

        then:
        accepted.size() >= 3
        unread == []
        unreadInFile == []

        where:
        [type, scalar] << [["byte", "short", "int", "long", "float", "double", "java.math.BigInteger", "java.math.BigDecimal"],
                           ["Int", "Long", "BigInteger", "BigDecimal", "Float"]].combinations()
    }

    void "a schema file with a number that the scalar does not read fails the build: #type on #scalar, #literal"() {
        expect:
        !wiredReads(scalar, literal, renamed)
        refusals(type, scalar, value, literal, false, false)[0].contains("has the default value " + literal + " in the schema, but the @Bindable of value gives it " + expected)

        where:
        type                   | scalar       | value   | renamed                                    | literal  | expected
        "java.math.BigInteger" | "BigInteger" | "1" + "0" * 100 | NOT_RENAMED                        | "1E+100" | '"1' + "0" * 100 + '"'
        "java.math.BigInteger" | "BigInteger" | "100"   | NOT_RENAMED                                | "1E+2"   | "100"
        "long"                 | "Long"       | "10"    | NOT_RENAMED                                | "10.0"   | "10"
        "long"                 | "BigDecimal" | "100"   | [Long: ["BigDecimal"], BigDecimal: []]     | "1E+2"   | "100"
        "java.math.BigInteger" | "BigDecimal" | "1e100" | [BigInteger: ["BigDecimal"], BigDecimal: []] | "1E+100" | '"1' + "0" * 100 + '"'
    }

    void "a schema file may write a number that is too long for a literal with an exponent or as a string: #type, #literal"() {
        expect:
        refusals(type, "BigDecimal", "1e400", literal, false, false) == [null]

        where:
        type                   | literal
        "java.math.BigDecimal" | "1E+400"
        "java.math.BigDecimal" | "10e399"
        "java.math.BigInteger" | '"1E+400"'
        "java.math.BigInteger" | '"1' + '0' * 400 + '"'
    }

    void "a schema file with another number than one that is too long for a literal fails the build: #literal"() {
        expect:
        refusals("java.math.BigInteger", "BigDecimal", "1e400", literal, false, false)[0].contains("has the default value " + literal + " in the schema")

        where:
        literal << ["1E+401", '"1E+401"', '"ten"', "true"]
    }

    void "a default value of a type that has no scalar to rename fails the build under a scalar of the application: #type on #scalar"() {
        expect:
        refusals(type, scalar, value, literal, generated, true).every {
            it != null && it.contains("of type " + scalar + ": the type " + scalar + " has no default value from @Bindable")
        }

        where:
        type                    | scalar  | value        | generated | literal
        "java.lang.Integer"     | "Cents" | "10"         | true      | '10'
        "java.lang.String"      | "Email" | "a"          | true      | '"a"'
        "java.time.LocalDate[]" | "Days"  | "2020-01-31" | false     | '"2020-01-31"'
    }

    /**
     * @return the default value that the build gives a field, or null if it refuses it
     */
    private static Value literal(String scalar, String value, ClassElement javaType) {
        try {
            return BindableDefaults.read(scalar, value, javaType)
        } catch (IllegalArgumentException e) {
            return null
        }
    }

    private static Value parsed(String literal) {
        try {
            return new Parser().parseValue(literal)
        } catch (InvalidSyntaxException e) {
            return null
        }
    }

    /**
     * @return whether the scalar that the application wires under the name reads the literal of the schema
     */
    private static boolean wiredReads(String scalar, String literal, Map<String, List<String>> renamed) {
        // a built-in scalar without a new name is disabled
        ScalarsConfiguration configuration = new ScalarsConfiguration()
        configuration.disabled = renamed.findAll { it.value.isEmpty() }.keySet()
        configuration.aliases = renamed.findAll { !it.value.isEmpty() }.collectEntries { [it.key, it.value[0]] }
        GraphQLScalarType wired = GraphQLApiFactory.effectiveScalars(configuration, []).types()[scalar] ?: ScalarInfo.GRAPHQL_SPECIFICATION_SCALARS.find { it.name == scalar }
        try {
            wired.coercing.parseLiteral(new Parser().parseValue(literal), CoercedVariables.emptyVariables(), GraphQLContext.getDefault(), Locale.ROOT)
            return true
        } catch (CoercingParseLiteralException e) {
            return false
        }
    }

    private boolean accepts(String type, String scalar, String value, String literal, boolean generated, boolean mapped) {
        refusals(type, scalar, value, literal, generated, mapped).each { assert it == null }
        return true
    }

    /**
     * @param mapped whether the processor option maps the type to the scalar
     * @return why each kind of schema fails the build, or null
     */
    private List<String> refusals(String type, String scalar, String value, String literal, boolean generated, boolean mapped) {
        if (mapped) {
            String javaType = type.replaceAll(/.*<|>/, "").replace("java.util.OptionalLong", "long")
            options[GraphQLApiVisitor.SCALARS_OPTION] = javaType + "=" + scalar
        }
        List<String> failures = []
        if (generated) {
            options[SchemaFiles.MODE_OPTION] = SchemaFiles.CODE_FIRST
            failures << failure {
                String sdl = compile(type, value).find { it.toUri().toString().endsWith("/schema.graphqls") }.getCharContent(true)
                assert sdl.contains("value: " + scalar + " = " + literal + "\n")
            }
            options.remove(SchemaFiles.MODE_OPTION)
        }
        Path directory = Files.createDirectories(tempDir.resolve("schema"))
        Files.writeString(directory.resolve("schema.graphqls"), "scalar " + scalar
                + " type Query { search(search: SearchInput): String } input SearchInput { value: " + scalar + " = " + literal + " }")
        options[GraphQLApiVisitor.SCHEMA_DIR_OPTION] = directory.toString()
        failures << failure { compile(type, value) }
        return failures
    }

    private static String failure(Closure<?> compilation) {
        try {
            compilation.call()
            return null
        } catch (RuntimeException e) {
            return e.message
        }
    }

    private Iterable<?> compile(String type, String value) {
        return newJavaParser().generate("test.Api", source(type, value))
    }

    private static String source(String type, String value) {
        return '''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.core.bind.annotation.Bindable;
            import io.micronaut.graphql.InputValue;
            import io.micronaut.graphql.annotation.*;

            enum Genre { FICTION, HISTORY }

            @Introspected
            record Search(@Bindable(defaultValue = "''' + value + '''") ''' + type + ''' value) {}

            @GraphQLApi
            class Api {
                @Query
                String search(Search search) { return String.valueOf(search.value()); }
            }
        '''
    }

    @Override
    protected JavaParser newJavaParser() {
        Map<String, String> processorOptions = new LinkedHashMap<>(options)
        return new JavaParser() {
            @Override
            protected Set<String> getCompilerOptions() {
                Set<String> compilerOptions = new LinkedHashSet<>(super.getCompilerOptions())
                processorOptions.each { name, value -> compilerOptions << ("-A" + name + "=" + value).toString() }
                return compilerOptions
            }
        }
    }
}
