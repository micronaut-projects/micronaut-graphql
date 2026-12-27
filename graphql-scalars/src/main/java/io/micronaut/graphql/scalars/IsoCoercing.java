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
package io.micronaut.graphql.scalars;

import graphql.GraphQLContext;
import graphql.execution.CoercedVariables;
import graphql.language.StringValue;
import graphql.language.Value;
import graphql.schema.Coercing;
import graphql.schema.CoercingParseLiteralException;
import graphql.schema.CoercingParseValueException;
import graphql.schema.CoercingSerializeException;
import graphql.schema.GraphQLScalarType;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.time.DateTimeException;
import java.util.Locale;
import java.util.function.Function;

/**
 * Converts a {@code java.time} type to and from its ISO-8601 string. The error of an input shows the
 * client's own value; the error of an output, which the client receives too, shows only the type of
 * the server's value.
 *
 * @param name  the name of the scalar
 * @param type  the Java type
 * @param parse reads the string, and throws {@link DateTimeException}, or {@link ArithmeticException}
 *              for a number that overflows, for one that is not valid
 * @param print writes the string
 * @param <T>   the Java type
 * @since 6.0.0
 */
@Internal
record IsoCoercing<T>(String name, Class<T> type, Function<String, T> parse,
                      Function<? super T, String> print) implements Coercing<T, String> {

    private static final int MAX_DESCRIBED = 64;

    static <T> GraphQLScalarType scalar(String name, String description, Class<T> type, Function<String, T> parse,
                                        Function<? super T, String> print) {
        return GraphQLScalarType.newScalar()
                .name(name)
                .description(description)
                .coercing(new IsoCoercing<>(name, type, parse, print))
                .build();
    }

    @Override
    public String serialize(Object value, GraphQLContext context, Locale locale) {
        if (type.isInstance(value)) {
            return print.apply(type.cast(value));
        }
        if (value instanceof String string) {
            try {
                return print.apply(parse.apply(string));
            } catch (DateTimeException | ArithmeticException e) {
                // the message of the cause has the text
                throw unwritable("an ISO-8601 " + name, value);
            }
        }
        throw unwritable("an ISO-8601 " + name, value);
    }

    @Override
    public T parseValue(Object input, GraphQLContext context, Locale locale) {
        if (type.isInstance(input)) {
            return type.cast(input);
        }
        if (input instanceof String string) {
            return read(string, CoercingParseValueException::new);
        }
        throw new CoercingParseValueException(expected(input));
    }

    @Override
    public T parseLiteral(Value<?> input, CoercedVariables variables, GraphQLContext context, Locale locale) {
        if (input instanceof StringValue string) {
            return read(string.getValue(), CoercingParseLiteralException::new);
        }
        throw new CoercingParseLiteralException(expected(input));
    }

    @Override
    public Value<?> valueToLiteral(Object input, GraphQLContext context, Locale locale) {
        return new StringValue(serialize(input, context, locale));
    }

    /**
     * @param expected what the scalar writes
     * @param value    the value of the server that it cannot write
     * @return the error, which has the type of the value but not the value or a cause
     */
    static CoercingSerializeException unwritable(String expected, Object value) {
        String type = value.getClass().getSimpleName();
        if (type.isEmpty()) {
            // an anonymous class
            type = value.getClass().getName();
        }
        return new CoercingSerializeException("Expected " + expected + " but was "
                + (value instanceof String ? "a String that is not one" : type));
    }

    private T read(String text, Function<String, RuntimeException> error) {
        try {
            return parse.apply(text);
        } catch (DateTimeException | ArithmeticException e) {
            throw error.apply(expected(text));
        }
    }

    private String expected(@Nullable Object actual) {
        String text = described(actual);
        return "Expected an ISO-8601 " + name + " but was "
                + (text.length() > MAX_DESCRIBED ? text.substring(0, MAX_DESCRIBED) + "..." : text);
    }

    /**
     * @return a string, a number or a boolean as it is, and another value by its type
     */
    private static String described(@Nullable Object value) {
        if (value == null || value instanceof CharSequence || value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        String type = value.getClass().getSimpleName();
        return type.isEmpty() ? value.getClass().getName() : type;
    }
}
