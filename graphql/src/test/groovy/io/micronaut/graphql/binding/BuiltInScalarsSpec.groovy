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
import graphql.language.FloatValue
import graphql.language.IntValue
import graphql.language.StringValue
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
}
