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
package io.micronaut.graphql.binding;

import graphql.GraphQLContext;
import graphql.execution.CoercedVariables;
import graphql.language.FloatValue;
import graphql.language.IntValue;
import graphql.language.StringValue;
import graphql.language.Value;
import graphql.schema.Coercing;
import graphql.schema.CoercingParseLiteralException;
import graphql.schema.CoercingParseValueException;
import graphql.schema.CoercingSerializeException;
import graphql.schema.GraphQLScalarType;
import io.micronaut.core.annotation.Internal;
import io.micronaut.graphql.GraphQLUploadScalar;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoField;
import java.time.temporal.TemporalAccessor;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * The scalars that a code-first schema declares for Java types the GraphQL built-in scalars do
 * not cover, among them {@link GraphQLUploadScalar#UPLOAD} for the files of multipart requests.
 * Each is wired when the schema declares a scalar of its name, unless a
 * {@link RuntimeWiringConfigurer} wires its own. Numbers are written as JSON numbers, and dates
 * and times as ISO-8601 strings, as their {@code toString} writes them, but with the seconds also
 * when they are zero, which RFC 3339 requires of a date and time with an offset.
 *
 * @since 6.0.0
 */
@Internal
final class BuiltInScalars {

    /**
     * The scalars, by name.
     */
    static final Map<String, GraphQLScalarType> SCALARS = Map.of(
            "Long", number("Long", "A 64-bit integer", BuiltInScalars::toLong, false),
            "BigInteger", number("BigInteger", "An integer of any size", BuiltInScalars::toBigInteger, false),
            "BigDecimal", number("BigDecimal", "A decimal number of any precision", BuiltInScalars::toBigDecimal, true),
            "Date", temporal("Date", "An ISO-8601 date, such as 2026-12-11", LocalDate::parse, LocalDate.class),
            "Time", temporal("Time", "An ISO-8601 time, with an offset, such as 10:15:30Z, or without one, such as 10:15:30",
                    text -> DateTimeFormatter.ISO_TIME.parseBest(text, OffsetTime::from, LocalTime::from), LocalTime.class, OffsetTime.class),
            "LocalDateTime", temporal("LocalDateTime", "An ISO-8601 date and time without an offset, such as 2026-12-11T10:15:30",
                    LocalDateTime::parse, LocalDateTime.class),
            "DateTime", temporal("DateTime", "An ISO-8601 date and time with an offset, such as 2026-12-11T10:15:30Z",
                    OffsetDateTime::parse, OffsetDateTime.class, ZonedDateTime.class, Instant.class),
            GraphQLUploadScalar.NAME, GraphQLUploadScalar.UPLOAD);

    /**
     * The most digits a number may have, and the largest scale, so that converting a value does
     * not take time or memory out of proportion to the request.
     */
    static final int MAX_DIGITS = 1000;

    /**
     * The most characters the text of a number may have: its digits, sign, decimal point and exponent.
     */
    static final int MAX_LENGTH = MAX_DIGITS + 16;

    private static final int MAX_DESCRIBED = 64;

    private static final String BUT_WAS = " but was ";

    private BuiltInScalars() {
    }

    private static GraphQLScalarType number(String name, String description, Function<Object, @Nullable Object> convert,
                                            boolean allowFloatLiteral) {
        return GraphQLScalarType.newScalar()
                .name(name)
                .description(description)
                .coercing(new NumberCoercing(name, convert, allowFloatLiteral))
                .build();
    }

    private static GraphQLScalarType temporal(String name, String description, Function<String, TemporalAccessor> parse,
                                              Class<?>... types) {
        return GraphQLScalarType.newScalar()
                .name(name)
                .description(description)
                .coercing(new TemporalCoercing(name, parse, types))
                .build();
    }

    private static @Nullable Object toLong(Object value) {
        if (value instanceof Long l) {
            return l;
        }
        if (value instanceof Integer || value instanceof Short || value instanceof Byte) {
            return ((Number) value).longValue();
        }
        BigDecimal decimal = toBigDecimal(value);
        if (decimal == null || integerDigits(decimal) > 19) {
            return null;
        }
        BigInteger integer = toBigInteger(decimal);
        if (integer == null || integer.bitLength() > 63) {
            return null;
        }
        return integer.longValue();
    }

    /**
     * @param value a number, or its text
     * @return the integer that it is, or null if it is not one, or has more digits than
     * {@link #MAX_DIGITS}
     */
    static @Nullable BigInteger toBigInteger(Object value) {
        BigDecimal decimal = toBigDecimal(value);
        // an exponent such as 1e999999999 would otherwise be expanded to a billion digits
        if (decimal == null || integerDigits(decimal) > MAX_DIGITS) {
            return null;
        }
        try {
            return decimal.toBigIntegerExact();
        } catch (ArithmeticException e) {
            return null;
        }
    }

    private static long integerDigits(BigDecimal decimal) {
        return (long) decimal.precision() - decimal.scale();
    }

    /**
     * @param value a number, or its text
     * @return the decimal number that it is, or null if it is not one, or has more digits or a
     * larger scale than {@link #MAX_DIGITS}
     */
    static @Nullable BigDecimal toBigDecimal(Object value) {
        if (value instanceof String string && string.length() > MAX_LENGTH) {
            return null;
        }
        BigDecimal decimal = decimal(value);
        if (decimal == null || decimal.precision() > MAX_DIGITS || Math.abs((long) decimal.scale()) > MAX_DIGITS) {
            return null;
        }
        return decimal;
    }

    private static @Nullable BigDecimal decimal(Object value) {
        try {
            return switch (value) {
                case BigDecimal decimal -> decimal;
                case BigInteger integer -> new BigDecimal(integer);
                case Long l -> BigDecimal.valueOf(l);
                case Integer i -> BigDecimal.valueOf(i);
                case Short s -> BigDecimal.valueOf(s);
                case Byte b -> BigDecimal.valueOf(b);
                case Number number -> new BigDecimal(number.toString());
                case String string -> new BigDecimal(string.trim());
                default -> null;
            };
        } catch (RuntimeException e) {
            // not the text of a number, or a Number whose toString fails
            return null;
        }
    }

    private static String expected(String what, Object actual) {
        return "Expected a " + what + BUT_WAS + describe(actual);
    }

    private static String describe(Object value) {
        String text = String.valueOf(value);
        return value.getClass().getSimpleName() + " " + (text.length() > MAX_DESCRIBED ? text.substring(0, MAX_DESCRIBED) + "..." : text);
    }

    /**
     * @param expected what the scalar writes
     * @param value    the value of the server that it cannot write
     * @return the error, which the client receives: it has the type of the value, but not the value
     */
    private static CoercingSerializeException unwritable(String expected, Object value) {
        String type = value.getClass().getSimpleName();
        if (type.isEmpty()) {
            // an anonymous class
            type = value.getClass().getName();
        }
        return new CoercingSerializeException("Expected " + expected + BUT_WAS
                + (value instanceof String ? "a String that is not one" : type));
    }

    /**
     * Converts numbers, which are written as JSON numbers.
     */
    private static final class NumberCoercing implements Coercing<Object, Object> {

        private final String name;
        private final Function<Object, @Nullable Object> convert;
        private final boolean allowFloatLiteral;

        private NumberCoercing(String name, Function<Object, @Nullable Object> convert, boolean allowFloatLiteral) {
            this.name = name;
            this.convert = convert;
            this.allowFloatLiteral = allowFloatLiteral;
        }

        @Override
        public Object serialize(Object dataFetcherResult, GraphQLContext context, Locale locale) {
            Object value = convert.apply(dataFetcherResult);
            if (value == null) {
                throw unwritable("a " + name, dataFetcherResult);
            }
            return value;
        }

        @Override
        public Object parseValue(Object input, GraphQLContext context, Locale locale) {
            Object value = input instanceof Number || input instanceof String ? convert.apply(input) : null;
            if (value == null) {
                throw new CoercingParseValueException(expected(name, input));
            }
            return value;
        }

        @Override
        public Object parseLiteral(Value<?> input, CoercedVariables variables, GraphQLContext context, Locale locale) {
            Object literal = switch (input) {
                case IntValue intValue -> intValue.getValue();
                case FloatValue floatValue -> allowFloatLiteral ? floatValue.getValue() : null;
                case StringValue stringValue -> stringValue.getValue();
                default -> null;
            };
            Object value = literal == null ? null : convert.apply(literal);
            if (value == null) {
                throw new CoercingParseLiteralException(expected(name, input));
            }
            return value;
        }

        @Override
        public Value<?> valueToLiteral(Object input, GraphQLContext context, Locale locale) {
            Object value = serialize(input, context, locale);
            return value instanceof BigDecimal decimal ? new FloatValue(decimal) : new IntValue(new BigInteger(value.toString()));
        }
    }

    /**
     * Converts dates and times, which are written as ISO-8601 strings.
     */
    private static final class TemporalCoercing implements Coercing<Object, String> {

        private final String name;
        private final Function<String, TemporalAccessor> parser;
        private final Class<?>[] types;

        private TemporalCoercing(String name, Function<String, TemporalAccessor> parser, Class<?>[] types) {
            this.name = name;
            this.parser = parser;
            this.types = types;
        }

        @Override
        public String serialize(Object dataFetcherResult, GraphQLContext context, Locale locale) {
            if (isTemporal(dataFetcherResult)) {
                Object value = dataFetcherResult instanceof Instant instant ? atUtc(instant) : dataFetcherResult;
                return write((TemporalAccessor) (value instanceof ZonedDateTime zoned ? zoned.toOffsetDateTime() : value));
            }
            if (dataFetcherResult instanceof String string) {
                return write(parse(string, message -> unwritable(string)));
            }
            throw unwritable(dataFetcherResult);
        }

        @Override
        public Object parseValue(Object input, GraphQLContext context, Locale locale) {
            if (isTemporal(input)) {
                return input;
            }
            if (input instanceof String string) {
                return parse(string, CoercingParseValueException::new);
            }
            throw new CoercingParseValueException(expected(name + " string", input));
        }

        @Override
        public Object parseLiteral(Value<?> input, CoercedVariables variables, GraphQLContext context, Locale locale) {
            if (input instanceof StringValue string) {
                return parse(string.getValue(), CoercingParseLiteralException::new);
            }
            throw new CoercingParseLiteralException(expected(name + " string", input));
        }

        @Override
        public Value<?> valueToLiteral(Object input, GraphQLContext context, Locale locale) {
            return new StringValue(serialize(input, context, locale));
        }

        private OffsetDateTime atUtc(Instant instant) {
            try {
                return instant.atOffset(ZoneOffset.UTC);
            } catch (DateTimeException e) {
                // beyond the years that a date and time has
                throw unwritable(instant);
            }
        }

        private CoercingSerializeException unwritable(Object value) {
            return BuiltInScalars.unwritable("an ISO-8601 " + name, value);
        }

        /**
         * {@code toString} leaves out seconds and a fraction that are both zero.
         */
        private static String write(TemporalAccessor value) {
            if (value.isSupported(ChronoField.SECOND_OF_MINUTE) && value.get(ChronoField.SECOND_OF_MINUTE) == 0
                    && value.get(ChronoField.NANO_OF_SECOND) == 0) {
                return (value.isSupported(ChronoField.YEAR) ? DateTimeFormatter.ISO_DATE_TIME : DateTimeFormatter.ISO_TIME).format(value);
            }
            return value.toString();
        }

        /**
         * @return whether the value has one of the Java types of the scalar
         */
        private boolean isTemporal(Object value) {
            for (Class<?> type : types) {
                if (type.isInstance(value)) {
                    return true;
                }
            }
            return false;
        }

        private TemporalAccessor parse(String value, Function<String, RuntimeException> error) {
            try {
                return parser.apply(value);
            } catch (DateTimeParseException e) {
                String snippet = value.length() > MAX_DESCRIBED ? value.substring(0, MAX_DESCRIBED) + "..." : value;
                throw error.apply("Expected an ISO-8601 " + name + BUT_WAS + snippet);
            }
        }
    }
}
