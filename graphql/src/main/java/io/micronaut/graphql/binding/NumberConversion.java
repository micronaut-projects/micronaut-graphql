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

import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.type.Argument;

import java.math.BigDecimal;
import java.math.BigInteger;

/**
 * Converts a value with the conversion service, which gives a number that its target type cannot
 * hold as another one: 300 is 44 as a {@code byte}, and 1.5 is 1 as an {@code int}. Such a number
 * is refused here, as is an integer of more digits than {@link BuiltInScalars#MAX_DIGITS}. A decimal
 * number that a {@code float} or a {@code double} has no exact value for is rounded, as Java does.
 *
 * @since 6.0.0
 */
final class NumberConversion {

    private NumberConversion() {
    }

    /**
     * @param value             the value to convert, a number or any other
     * @param target            the type to convert to
     * @param conversionService the conversion service
     * @return the converted value
     * @throws ArithmeticException if the type cannot hold the number
     */
    static Object convertRequired(Object value, Argument<?> target, ConversionService conversionService) {
        Object source = value instanceof Number number ? checked(number, target) : value;
        Object converted = conversionService.convertRequired(source, target);
        // unless it is the infinity that was given, as a number or as text
        if (isInfinite(converted) && !value.toString().strip().endsWith("Infinity")) {
            throw refused(value, target);
        }
        return converted;
    }

    /**
     * @return the number to convert, which the target type can hold unless it is too large for a
     * {@code float} or a {@code double}
     */
    private static Number checked(Number number, Argument<?> target) {
        Class<?> type = target.getWrapperType();
        if (type == BigDecimal.class && number instanceof BigInteger integer) {
            // the conversion service reads the digits that it writes, which takes long if they are many
            return new BigDecimal(integer);
        }
        boolean isBigInteger = type == BigInteger.class;
        if (!isBigInteger && type != Byte.class && type != Short.class && type != Integer.class && type != Long.class) {
            return number;
        }
        try {
            return isBigInteger ? wholeNumber(number) : inRange(number, type);
        } catch (ArithmeticException | NumberFormatException e) {
            // a fraction, more than a long has, or neither a number nor finite
            throw refused(number, target);
        }
    }

    /**
     * @return the exact {@link BigInteger} of a decimal number, which the conversion service gives
     * for a {@code double} by way of a {@code long}, or any other number as it is
     */
    @SuppressWarnings("java:S2111") // the exact value of the double, not the shortest decimal that reads as it
    private static Number wholeNumber(Number number) {
        if (number instanceof Double || number instanceof Float) {
            return wholeNumber(new BigDecimal(number.doubleValue()));
        }
        if (number instanceof BigDecimal decimal) {
            BigInteger integer = BuiltInScalars.toBigInteger(decimal);
            if (integer == null) {
                throw new ArithmeticException("A fraction, or too many digits");
            }
            return integer;
        }
        return number;
    }

    @SuppressWarnings("java:S2111") // the exact value: -2^63 is a long, and its shortest decimal is not
    private static Number inRange(Number number, Class<?> type) {
        long value = switch (number) {
            case BigInteger integer -> integer.longValueExact();
            case BigDecimal decimal -> decimal.longValueExact();
            case Double d -> new BigDecimal(d).longValueExact();
            case Float f -> new BigDecimal(f).longValueExact();
            default -> number.longValue();
        };
        boolean inRange = type == Long.class
                || type == Integer.class && value == (int) value
                || type == Short.class && value == (short) value
                || type == Byte.class && value == (byte) value;
        if (!inRange) {
            throw new ArithmeticException("Out of range");
        }
        return number;
    }

    private static boolean isInfinite(Object value) {
        return value instanceof Double d && d.isInfinite() || value instanceof Float f && f.isInfinite();
    }

    private static ArithmeticException refused(Object value, Argument<?> target) {
        return new ArithmeticException(value + " is not a value of the type " + target.getType().getSimpleName());
    }
}
