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
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAccessor;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * The scalars that a code-first schema declares for Java types the GraphQL built-in scalars do
 * not cover. Each is wired when the schema declares a scalar of its name, unless a
 * {@link RuntimeWiringConfigurer} wires its own. Numbers are written as JSON numbers, and dates
 * and times as ISO-8601 strings.
 *
 * @since 6.0.0
 */
@Internal
final class BuiltInScalars {

    /**
     * The scalars, by name.
     */
    static final Map<String, GraphQLScalarType> SCALARS = Map.of(
            "Long", number("Long", "A 64-bit integer", BuiltInScalars::toLong),
            "BigInteger", number("BigInteger", "An integer of any size", BuiltInScalars::toBigInteger),
            "BigDecimal", number("BigDecimal", "A decimal number of any precision", BuiltInScalars::toBigDecimal),
            "Date", temporal("Date", "An ISO-8601 date, such as 2026-12-11", LocalDate::parse),
            "Time", temporal("Time", "An ISO-8601 local time, such as 10:15:30", LocalTime::parse),
            "LocalDateTime", temporal("LocalDateTime", "An ISO-8601 date and time without an offset, such as 2026-12-11T10:15:30",
                    LocalDateTime::parse),
            "DateTime", temporal("DateTime", "An ISO-8601 date and time with an offset, such as 2026-12-11T10:15:30Z",
                    OffsetDateTime::parse));

    private BuiltInScalars() {
    }

    private static GraphQLScalarType number(String name, String description, Function<Object, @Nullable Object> convert) {
        return GraphQLScalarType.newScalar()
                .name(name)
                .description(description)
                .coercing(new Coercing<Object, Object>() {
                    @Override
                    public Object serialize(Object dataFetcherResult, GraphQLContext context, Locale locale) {
                        Object value = convert.apply(dataFetcherResult);
                        if (value == null) {
                            throw new CoercingSerializeException("Expected a " + name + " but was " + describe(dataFetcherResult));
                        }
                        return value;
                    }

                    @Override
                    public Object parseValue(Object input, GraphQLContext context, Locale locale) {
                        Object value = input instanceof Number || input instanceof String ? convert.apply(input) : null;
                        if (value == null) {
                            throw new CoercingParseValueException("Expected a " + name + " but was " + describe(input));
                        }
                        return value;
                    }

                    @Override
                    public Object parseLiteral(Value<?> input, CoercedVariables variables, GraphQLContext context, Locale locale) {
                        Object literal = switch (input) {
                            case IntValue intValue -> intValue.getValue();
                            case FloatValue floatValue -> floatValue.getValue();
                            case StringValue stringValue -> stringValue.getValue();
                            default -> null;
                        };
                        Object value = literal == null ? null : convert.apply(literal);
                        if (value == null) {
                            throw new CoercingParseLiteralException("Expected a " + name + " but was " + input);
                        }
                        return value;
                    }

                    @Override
                    public Value<?> valueToLiteral(Object input, GraphQLContext context, Locale locale) {
                        Object value = serialize(input, context, locale);
                        return value instanceof BigDecimal decimal ? new FloatValue(decimal) : new IntValue(new BigInteger(value.toString()));
                    }
                })
                .build();
    }

    private static GraphQLScalarType temporal(String name, String description, Function<String, TemporalAccessor> parse) {
        return GraphQLScalarType.newScalar()
                .name(name)
                .description(description)
                .coercing(new Coercing<Object, String>() {
                    @Override
                    public String serialize(Object dataFetcherResult, GraphQLContext context, Locale locale) {
                        Object value = dataFetcherResult instanceof Instant instant ? instant.atOffset(ZoneOffset.UTC) : dataFetcherResult;
                        if (value instanceof ZonedDateTime zoned) {
                            value = zoned.toOffsetDateTime();
                        }
                        if (value instanceof TemporalAccessor) {
                            return value.toString();
                        }
                        if (value instanceof String string) {
                            return parse(string, CoercingSerializeException::new).toString();
                        }
                        throw new CoercingSerializeException("Expected a " + name + " but was " + describe(dataFetcherResult));
                    }

                    @Override
                    public Object parseValue(Object input, GraphQLContext context, Locale locale) {
                        if (input instanceof String string) {
                            return parse(string, CoercingParseValueException::new);
                        }
                        throw new CoercingParseValueException("Expected a " + name + " string but was " + describe(input));
                    }

                    @Override
                    public Object parseLiteral(Value<?> input, CoercedVariables variables, GraphQLContext context, Locale locale) {
                        if (input instanceof StringValue string) {
                            return parse(string.getValue(), CoercingParseLiteralException::new);
                        }
                        throw new CoercingParseLiteralException("Expected a " + name + " string but was " + input);
                    }

                    @Override
                    public Value<?> valueToLiteral(Object input, GraphQLContext context, Locale locale) {
                        return new StringValue(serialize(input, context, locale));
                    }

                    private TemporalAccessor parse(String value, Function<String, RuntimeException> error) {
                        try {
                            return parse.apply(value);
                        } catch (DateTimeParseException e) {
                            throw error.apply("Expected an ISO-8601 " + name + " but was " + value);
                        }
                    }
                })
                .build();
    }

    private static @Nullable Object toLong(Object value) {
        BigInteger integer = toBigInteger(value);
        if (integer == null || integer.bitLength() > 63) {
            return null;
        }
        return integer.longValue();
    }

    private static @Nullable BigInteger toBigInteger(Object value) {
        BigDecimal decimal = toBigDecimal(value);
        if (decimal == null) {
            return null;
        }
        try {
            return decimal.toBigIntegerExact();
        } catch (ArithmeticException e) {
            return null;
        }
    }

    private static @Nullable BigDecimal toBigDecimal(Object value) {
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
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String describe(Object value) {
        return value.getClass().getSimpleName() + " " + value;
    }
}
