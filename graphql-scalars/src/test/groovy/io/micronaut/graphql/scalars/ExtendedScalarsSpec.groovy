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
package io.micronaut.graphql.scalars

import graphql.GraphQL
import graphql.GraphQLContext
import graphql.schema.CoercingParseValueException
import graphql.schema.CoercingSerializeException
import io.micronaut.context.ApplicationContext
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.json.JsonMapper
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.time.Year
import java.time.YearMonth

/**
 * A schema-first application whose SDL declares every scalar of the module.
 */
class ExtendedScalarsSpec extends Specification {

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(["spec.name": "ExtendedScalarsSpec"])

    void "#scalar takes a variable and a literal, and writes the value back"() {
        given:
        String literal = written instanceof String ? "\"$written\"" : written.toString()

        when:
        def variable = execute(context, "query(\$value: $scalar!) { $field(value: \$value) }", [value: written])
        def inline = execute(context, "{ $field(value: $literal) }")

        then:
        variable.errors == []
        inline.errors == []
        variable.data == [(field): written]
        inline.data == [(field): written]

        where:
        scalar             | written
        "YearMonth"        | "2026-12"
        "Year"             | "0999"
        "Duration"         | "PT1H30M"
        "Period"           | "P1Y2M3D"
        "Url"              | "https://micronaut.io/docs"
        "UUID"             | "3f2b8c1e-9d4a-4e57-8a31-6c0f5b7d2e90"
        "Locale"           | "de-DE"
        "Currency"         | "EUR"
        "PositiveInt"      | 1
        "NegativeInt"      | -1
        "NonPositiveInt"   | 0
        "NonNegativeInt"   | 0
        "PositiveFloat"    | 1.5d
        "NegativeFloat"    | -1.5d
        "NonPositiveFloat" | 0.0d
        "NonNegativeFloat" | 0.0d
        field = field(scalar)
    }

    void "#scalar rejects #input as a variable and as a literal"() {
        when:
        def variable = execute(context, "query(\$value: $scalar!) { $field(value: \$value) }", [value: input])
        def inline = execute(context, "{ $field(value: $literal) }")

        then:
        variable.errors.size() == 1
        variable.errors[0].message.contains(variableError)
        inline.errors.size() == 1
        inline.errors[0].message.contains(literalError)

        where:
        scalar        | field         | input      | literal        | variableError                                     | literalError
        "Duration"    | "duration"    | "tomorrow" | '"tomorrow"'   | "Expected an ISO-8601 Duration but was tomorrow"  | variableError
        "Period"      | "period"      | 1          | "1"            | "Expected an ISO-8601 Period but was 1"           | "Expected an ISO-8601 Period but was IntValue"
        "Period"      | "period"      | "P2147483647W" | '"P2147483647W"' | "Expected an ISO-8601 Period but was P2147483647W" | variableError
        "PositiveInt" | "positiveInt" | 0          | "0"            | "The value must be a positive integer"            | variableError
    }

    void "the error of a value that is no Duration describes #kind"() {
        given:
        def coercing = context.getBean(GraphQL).graphQLSchema.getType("Duration").coercing

        when:
        coercing.parseValue(value, GraphQLContext.default, Locale.ROOT)

        then:
        CoercingParseValueException e = thrown()
        e.message.endsWith("but was " + described)

        where:
        kind             | value                || described
        "a long string"  | "x" * 5000           || "x" * 64 + "..."
        "a long number"  | 10G**5000            || "1" + "0" * 63 + "..."
        "an object"      | [secret: "s3cret"]   || "LinkedHashMap"
    }

    void "#scalar writes #value so that it reads it back"() {
        given:
        def coercing = context.getBean(GraphQL).graphQLSchema.getType(scalar).coercing

        when:
        String written = coercing.serialize(value, GraphQLContext.default, Locale.ROOT)

        then:
        written == text
        coercing.parseValue(written, GraphQLContext.default, Locale.ROOT) == value

        where:
        scalar      | value                  | text
        "Year"      | Year.of(10000)         | "+10000"
        "Year"      | Year.of(-5)            | "-0005"
        "YearMonth" | YearMonth.of(10000, 1) | "+10000-01"
        "YearMonth" | YearMonth.of(999, 1)   | "0999-01"
        "YearMonth" | YearMonth.of(-5, 1)    | "-0005-01"
    }

    void "the error of a #scalar that cannot write the server's #kind names its field and type, not its value"() {
        when:
        def result = execute(context, "query(\$kind: String!) { unwritable(kind: \$kind) { $field } }", [kind: kind])

        then:
        result.data == [unwritable: [(field): null]]
        result.errors*.message == ["Can't serialize value (/unwritable/$field) : $message" as String]
        result.errors[0].path == ["unwritable", field]

        and: "nothing that a client receives has the value"
        !result.response.contains("s3cret")

        where:
        [scalar, kind, message] << unwritable()
        field = field(scalar)
    }

    private static List<List<String>> unwritable() {
        Map<String, String> expected = [
                YearMonth: "an ISO-8601 YearMonth", Year: "an ISO-8601 Year", Duration: "an ISO-8601 Duration",
                Period: "an ISO-8601 Period", Url: "a Url", Currency: "a Currency"
        ]
        Map<String, String> actual = [
                "text": "a String that is not one", "long text": "a String that is not one", "empty text": "a String that is not one",
                "entity": "Account", "entity whose toString fails": "Account", "relative URI": "URI",
                "anonymous class": "example.scalars.EchoApi\$1"
        ]
        [expected.entrySet(), actual.entrySet()].combinations().collect { scalar, kind ->
            [scalar.key, kind.key, "Expected $scalar.value but was $kind.value" as String]
        }
    }

    void "the error of a #scalar of another library has no value of the server either, for #kind"() {
        when:
        def result = execute(context, "query(\$kind: String!) { unwritable(kind: \$kind) { $field } }", [kind: kind])

        then:
        result.errors*.path == [["unwritable", field]]
        !result.response.contains("s3cret")

        where:
        [scalar, kind] << [
                ["UUID", "Locale", "PositiveInt", "NegativeInt", "NonPositiveInt", "NonNegativeInt",
                 "PositiveFloat", "NegativeFloat", "NonPositiveFloat", "NonNegativeFloat"],
                ["text", "long text", "entity", "entity whose toString fails", "relative URI", "anonymous class"]
        ].combinations() - [["Locale", "text"], ["Locale", "long text"]] // these are language tags
        field = field(scalar)
    }

    void "the literal of a value that #scalar cannot write is an error without the value"() {
        given:
        def coercing = context.getBean(GraphQL).graphQLSchema.getType(scalar).coercing

        when:
        coercing.valueToLiteral(value, GraphQLContext.default, Locale.ROOT)

        then:
        def e = thrown(CoercingSerializeException)
        !e.message.contains("s3cret")
        e.cause == null

        where:
        [scalar, value] << [["YearMonth", "Year", "Duration", "Period", "Url", "Currency", "UUID"], ["s3cret", ["s3cret"]]].combinations()
    }

    void "a JSON argument reaches an Object parameter as #javaClass"() {
        when:
        def variable = execute(context, 'query($value: JSON!) { json(value: $value) jsonClass(value: $value) }', [value: value])
        def inline = execute(context, "{ json(value: $literal) jsonClass(value: $literal) }")

        then:
        variable.errors == []
        inline.errors == []
        variable.data.json == value
        variable.data.jsonClass == javaClass
        inline.data.jsonClass == inlineClass
        inline.data.json == value

        where:
        value                    | literal                  | javaClass | inlineClass
        [a: [1, "two"], b: true] | '{a: [1, "two"], b: true}' | "map"     | "map"
        "text"                   | '"text"'                 | "String"  | "String"
        7                        | "7"                      | "Integer" | "BigInteger"
        [1, null]                | "[1, null]"              | "list"    | "list"
        true                     | "true"                   | "Boolean" | "Boolean"
    }

    void "a JSON object, or null, reaches a Map parameter and a Map input field"() {
        when:
        def argument = execute(context, 'query($value: JSON) { jsonObject(value: $value) }', [value: value])
        def field = execute(context, 'query($value: JSON) { jsonFields(value: {object: $value, any: $value}) { object any } }', [value: value])

        then:
        argument.errors == []
        argument.data == [jsonObject: value]
        field.errors == []
        field.data == [jsonFields: [object: value, any: value]]

        where:
        value << [[a: [b: "c"]], [:], null]
    }

    void "a JSON value that is no object, #value, reaches an Object input field, and is an error of a Map"() {
        when:
        def any = execute(context, 'query($value: JSON) { jsonFields(value: {any: $value}) { any } }', [value: value])
        def argument = execute(context, 'query($value: JSON) { jsonObject(value: $value) }', [value: value])
        def field = execute(context, 'query($value: JSON) { jsonFields(value: {object: $value}) { object } }', [value: value])

        then:
        any.errors == []
        any.data == [jsonFields: [any: value]]
        argument.errors*.message == ["Invalid value for value: expected Map"]
        field.errors*.message == ["Invalid value for value.object: expected Map"]

        where:
        value << [[1, [a: null]], [], "text", 7, 1.5d, true]
    }

    void "a provider of the application wins over the module's"() {
        given:
        ApplicationContext app = ApplicationContext.run(["spec.name": "ExtendedScalarsSpec", "spec.user-url": "true"])

        expect:
        app.getBean(GraphQL).graphQLSchema.getType("Url").description == "the application's Url"
        app.getBean(GraphQL).graphQLSchema.getType("UUID").description != null

        cleanup:
        app.close()
    }

    // UUID is the one name that does not start with a single capital
    private static String field(String scalar) {
        scalar == "UUID" ? "uuid" : scalar.uncapitalize()
    }

    private static Map execute(ApplicationContext context, String query, Map<String, Object> variables = [:]) {
        def result = context.getBean(GraphQLExecutor)
                .execute(GraphQLRequest.builder(query).variables(variables).build())
                .toCompletableFuture()
                .join()
        // as a client receives it
        JsonMapper mapper = context.getBean(JsonMapper)
        String response = mapper.writeValueAsString(result.toSpecification())
        [errors: result.errors, response: response, data: result.data == null ? null : mapper.readValue(mapper.writeValueAsBytes(result.data), Map)]
    }
}
