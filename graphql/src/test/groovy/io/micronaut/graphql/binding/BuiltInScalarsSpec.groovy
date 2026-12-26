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

import graphql.GraphQLContext
import graphql.execution.CoercedVariables
import graphql.language.BooleanValue
import graphql.language.FloatValue
import graphql.language.IntValue
import graphql.language.StringValue
import graphql.parser.Parser
import graphql.schema.CoercingParseLiteralException
import graphql.schema.CoercingParseValueException
import graphql.schema.CoercingSerializeException
import spock.lang.Specification

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.OffsetTime
import java.time.ZoneOffset
import java.time.ZonedDateTime

class BuiltInScalarsSpec extends Specification {

    private static final GraphQLContext CONTEXT = GraphQLContext.getDefault()

    void "#name accepts #input"() {
        expect:
        BuiltInScalars.SCALARS[name].coercing.parseValue(input, CONTEXT, Locale.ROOT) == expected

        where:
        name         | input                    | expected
        'Long'       | '9223372036854775807'    | Long.MAX_VALUE
        'Long'       | 42                       | 42L
        'BigInteger' | '1' + '0' * 999          | new BigInteger('1' + '0' * 999)
        'BigInteger' | '1e5'                    | 100000G
        'BigDecimal' | '0.' + '1' * 999         | new BigDecimal('0.' + '1' * 999)
    }

    void "a BigDecimal keeps the digits of a literal and of a string"() {
        given:
        def coercing = BuiltInScalars.SCALARS['BigDecimal'].coercing
        BigDecimal expected = new BigDecimal('98765432109876543.21')

        expect:
        coercing.parseLiteral(Parser.parseValue('98765432109876543.21'), CoercedVariables.emptyVariables(), CONTEXT, Locale.ROOT) == expected
        coercing.parseValue('98765432109876543.21', CONTEXT, Locale.ROOT) == expected
    }

    void "#name rejects #description input without expanding it"() {
        when:
        BuiltInScalars.SCALARS[name].coercing.parseValue(input, CONTEXT, Locale.ROOT)

        then:
        def e = thrown(CoercingParseValueException)
        e.message.length() < 200

        where:
        name         | description                     | input
        'BigInteger' | 'a huge exponent'               | '1e999999999'
        'Long'       | 'a huge exponent'               | '1e999999999'
        'BigInteger' | 'too many digits'               | '1' * 1001
        'BigDecimal' | 'too many digits'               | '1' * 1001
        'BigDecimal' | 'a huge exponent'               | '1e999999999'
        'BigDecimal' | 'a tiny exponent'               | '1e-999999999'
        'BigDecimal' | 'a long string'                 | ' ' * 2000 + '1'
        'Long'       | 'a value out of range'          | '9223372036854775808'
    }

    void "a literal with a huge exponent is rejected"() {
        when:
        BuiltInScalars.SCALARS['BigInteger'].coercing.parseLiteral(
                new FloatValue(new BigDecimal('1e999999999')), CoercedVariables.emptyVariables(), CONTEXT, Locale.ROOT)

        then:
        thrown(CoercingParseLiteralException)

        expect:
        BuiltInScalars.SCALARS['Long'].coercing.parseLiteral(
                new IntValue(7G), CoercedVariables.emptyVariables(), CONTEXT, Locale.ROOT) == 7L
    }

    void "#name serializes a #value.class.simpleName"() {
        expect:
        BuiltInScalars.SCALARS[name].coercing.serialize(value, CONTEXT, Locale.ROOT) == expected

        where:
        name            | value                                                  | expected
        'Date'          | LocalDate.of(2026, 12, 11)                             | '2026-12-11'
        'Time'          | LocalTime.of(10, 15, 30)                               | '10:15:30'
        'Time'          | OffsetTime.parse('10:15:30+01:00')                     | '10:15:30+01:00'
        'Time'          | '10:15:30+01:00'                                       | '10:15:30+01:00'
        'LocalDateTime' | LocalDateTime.of(2026, 12, 11, 10, 15, 30)             | '2026-12-11T10:15:30'
        'DateTime'      | OffsetDateTime.of(2026, 12, 11, 10, 15, 30, 0, ZoneOffset.UTC) | '2026-12-11T10:15:30Z'
        'DateTime'      | Instant.parse('2026-12-11T10:15:30Z')                  | '2026-12-11T10:15:30Z'
        'DateTime'      | Instant.parse('2026-12-11T10:15:00Z')                  | '2026-12-11T10:15:00Z'
        'DateTime'      | OffsetDateTime.parse('2026-12-11T00:00+01:00')         | '2026-12-11T00:00:00+01:00'
        'DateTime'      | ZonedDateTime.parse('2026-12-11T10:15+01:00[Europe/Paris]') | '2026-12-11T10:15:00+01:00'
        'DateTime'      | Instant.parse('2026-12-11T10:15:00.500Z')              | '2026-12-11T10:15:00.500Z'
        'DateTime'      | '2026-12-11T10:15:30.120Z'                             | '2026-12-11T10:15:30.120Z'
        'LocalDateTime' | LocalDateTime.parse('2026-12-11T10:15:30.500')         | '2026-12-11T10:15:30.500'
        'Time'          | LocalTime.parse('10:15:00.500')                        | '10:15:00.500'
        'DateTime'      | '2026-12-11T10:15Z'                                    | '2026-12-11T10:15:00Z'
        'LocalDateTime' | LocalDateTime.of(2026, 12, 11, 10, 15)                 | '2026-12-11T10:15:00'
        'LocalDateTime' | '2026-12-11T10:15'                                     | '2026-12-11T10:15:00'
        'Time'          | LocalTime.of(10, 15)                                   | '10:15:00'
        'Time'          | OffsetTime.parse('10:15Z')                             | '10:15:00Z'
        'Time'          | '10:15'                                                | '10:15:00'
        'DateTime'      | OffsetDateTime.parse('2026-12-11T10:15:30+01:00').toZonedDateTime() | '2026-12-11T10:15:30+01:00'
        'Date'          | '2026-12-11'                                           | '2026-12-11'
    }

    void "#name rejects a #value.class.simpleName that is another temporal type"() {
        when:
        BuiltInScalars.SCALARS[name].coercing.serialize(value, CONTEXT, Locale.ROOT)

        then:
        thrown(CoercingSerializeException)

        where:
        name            | value
        'Date'          | LocalDateTime.of(2026, 12, 11, 10, 15, 30)
        'Date'          | LocalTime.of(10, 15)
        'Time'          | LocalDate.of(2026, 12, 11)
        'LocalDateTime' | OffsetDateTime.of(2026, 12, 11, 10, 15, 30, 0, ZoneOffset.UTC)
        'DateTime'      | LocalDateTime.of(2026, 12, 11, 10, 15, 30)
        'DateTime'      | LocalDate.of(2026, 12, 11)
    }

    void "the Time scalar reads #text as a #expected.class.simpleName"() {
        expect:
        BuiltInScalars.SCALARS['Time'].coercing.parseValue(text, CONTEXT, Locale.ROOT) == expected
        BuiltInScalars.SCALARS['Time'].coercing.parseValue(expected, CONTEXT, Locale.ROOT) === expected
        BuiltInScalars.SCALARS['Time'].coercing.parseLiteral(
                new StringValue(text), CoercedVariables.emptyVariables(), CONTEXT, Locale.ROOT) == expected

        where:
        text             | expected
        '10:15:30'       | LocalTime.of(10, 15, 30)
        '10:15'          | LocalTime.of(10, 15)
        '10:15:30+01:00' | OffsetTime.parse('10:15:30+01:00')
        '10:15:30Z'      | OffsetTime.parse('10:15:30Z')
    }

    void "a temporal literal is parsed"() {
        expect:
        BuiltInScalars.SCALARS['Date'].coercing.parseLiteral(
                new StringValue('2026-12-11'), CoercedVariables.emptyVariables(), CONTEXT, Locale.ROOT) == LocalDate.of(2026, 12, 11)
    }

    void "temporal parseValue accepts already typed instances and truncates invalid strings"() {
        given:
        def date = LocalDate.of(2026, 12, 11)

        expect:
        BuiltInScalars.SCALARS['Date'].coercing.parseValue(date, CONTEXT, Locale.ROOT) === date

        when:
        BuiltInScalars.SCALARS['Date'].coercing.parseValue('x' * 200, CONTEXT, Locale.ROOT)

        then:
        def e = thrown(CoercingParseValueException)
        e.message.length() < 120
        e.message.endsWith('...')
    }

    void "Long and BigInteger reject FloatValue literals and fast-path integral numbers"() {
        when:
        BuiltInScalars.SCALARS['Long'].coercing.parseLiteral(
                new FloatValue(new BigDecimal('1.0')), CoercedVariables.emptyVariables(), CONTEXT, Locale.ROOT)

        then:
        thrown(CoercingParseLiteralException)

        when:
        BuiltInScalars.SCALARS['BigInteger'].coercing.parseLiteral(
                new FloatValue(new BigDecimal('1.0')), CoercedVariables.emptyVariables(), CONTEXT, Locale.ROOT)

        then:
        thrown(CoercingParseLiteralException)

        expect:
        BuiltInScalars.SCALARS['Long'].coercing.parseValue(99L, CONTEXT, Locale.ROOT) == 99L
        BuiltInScalars.SCALARS['Long'].coercing.parseValue((byte) 7, CONTEXT, Locale.ROOT) == 7L
    }

    void "#name serializes the #value.class.simpleName #value as #expected"() {
        when:
        Object serialized = BuiltInScalars.SCALARS[name].coercing.serialize(value, CONTEXT, Locale.ROOT)

        then:
        serialized == expected
        serialized.class == expected.class

        where:
        name         | value              | expected
        'Long'       | 7                  | 7L
        'Long'       | (short) 7          | 7L
        'Long'       | 7G                 | 7L
        'Long'       | 7.00G              | 7L
        'Long'       | 7d                 | 7L
        'Long'       | ' 7 '              | 7L
        'BigInteger' | 7L                 | 7G
        'BigInteger' | (byte) 7           | 7G
        'BigInteger' | 7.0G               | 7G
        'BigDecimal' | 7                  | new BigDecimal('7')
        'BigDecimal' | (short) 7          | new BigDecimal('7')
        'BigDecimal' | 7G                 | new BigDecimal('7')
        'BigDecimal' | 1.5f               | new BigDecimal('1.5')
        'BigDecimal' | '1.50'             | new BigDecimal('1.50')
    }

    void "#name refuses to serialize #value"() {
        when:
        BuiltInScalars.SCALARS[name].coercing.serialize(value, CONTEXT, Locale.ROOT)

        then:
        def e = thrown(CoercingSerializeException)
        e.message == message

        where:
        name         | value                   | message
        'Long'       | 1.5G                    | 'Expected a Long but was BigDecimal'
        'Long'       | 'many'                  | 'Expected a Long but was a String that is not one'
        'Long'       | true                    | 'Expected a Long but was Boolean'
        'BigInteger' | Double.NaN              | 'Expected a BigInteger but was Double'
        'BigDecimal' | 'x' * 100               | 'Expected a BigDecimal but was a String that is not one'
        'Date'       | 5                       | 'Expected an ISO-8601 Date but was Integer'
        'Date'       | 'tomorrow'              | 'Expected an ISO-8601 Date but was a String that is not one'
    }

    void "#name refuses the input #input"() {
        when:
        BuiltInScalars.SCALARS[name].coercing.parseValue(input, CONTEXT, Locale.ROOT)

        then:
        def e = thrown(CoercingParseValueException)
        e.message == message

        where:
        name   | input      | message
        'Long' | true       | 'Expected a Long but was Boolean true'
        'Long' | '1.5'      | 'Expected a Long but was String 1.5'
        'Time' | 5          | 'Expected a Time string but was Integer 5'
        'Time' | '25:00'    | 'Expected an ISO-8601 Time but was 25:00'
    }

    void "#name accepts the literal #literal"() {
        expect:
        BuiltInScalars.SCALARS[name].coercing.parseLiteral(literal, CoercedVariables.emptyVariables(), CONTEXT, Locale.ROOT) == expected

        where:
        name         | literal                                       | expected
        'Long'       | new StringValue('7')                          | 7L
        'BigInteger' | new IntValue(7G)                              | 7G
        'BigDecimal' | new IntValue(7G)                              | new BigDecimal('7')
        'BigDecimal' | new FloatValue(1.5G)                          | 1.5G
        'BigDecimal' | new StringValue('1.5')                        | 1.5G
        'DateTime'   | new StringValue('2026-12-11T10:15:30+01:00')  | OffsetDateTime.parse('2026-12-11T10:15:30+01:00')
    }

    void "#name refuses the literal #literal"() {
        when:
        BuiltInScalars.SCALARS[name].coercing.parseLiteral(literal, CoercedVariables.emptyVariables(), CONTEXT, Locale.ROOT)

        then:
        def e = thrown(CoercingParseLiteralException)
        e.message.startsWith(message)

        where:
        name         | literal                                    | message
        'Long'       | new IntValue(new BigInteger('9' * 19))     | 'Expected a Long but was IntValue '
        'Long'       | new StringValue('many')                    | 'Expected a Long but was StringValue '
        'BigDecimal' | new BooleanValue(true)                     | 'Expected a BigDecimal but was BooleanValue '
        'Date'       | new IntValue(5G)                           | 'Expected a Date string but was IntValue '
        'Date'       | new StringValue('tomorrow')                | 'Expected an ISO-8601 Date but was tomorrow'
    }

    void "#name writes the default value #value as the literal #expected"() {
        given:
        def literal = BuiltInScalars.SCALARS[name].coercing.valueToLiteral(value, CONTEXT, Locale.ROOT)

        expect:
        literal.isEqualTo(expected)

        where:
        name         | value                       | expected
        'Long'       | 7                           | new IntValue(7G)
        'BigInteger' | '7'                         | new IntValue(7G)
        'BigDecimal' | 7                           | new FloatValue(new BigDecimal('7'))
        'Date'       | LocalDate.of(2026, 12, 11)  | new StringValue('2026-12-11')
        'DateTime'   | Instant.EPOCH               | new StringValue('1970-01-01T00:00:00Z')
    }
}
