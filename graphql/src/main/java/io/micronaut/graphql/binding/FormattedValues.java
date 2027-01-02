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

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.ConversionContext;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.convert.format.Format;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.annotation.GraphQLFormatLocale;
import io.micronaut.graphql.annotation.GraphQLInputFormat;
import io.micronaut.inject.annotation.MutableAnnotationMetadata;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.text.NumberFormat;
import java.text.ParseException;
import java.text.ParsePosition;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;

/**
 * Formats the values of the fields, and parses those of the arguments and input fields, whose
 * method, property or parameter has Micronaut's {@link Format}: the field or the argument is a
 * {@code String} in the schema, which the conversion service formats a date or a time into with
 * the pattern, and a number with a {@link DecimalFormat} of the pattern. The elements of a list
 * are formatted one by one.
 *
 * <p>The locale is that of {@link GraphQLFormatLocale} on the same element, which the module of
 * MicroProfile GraphQL sets for the locale of {@code @DateFormat} and {@code @NumberFormat}, else
 * the default locale. A number format with an empty pattern is the number format of the locale.</p>
 *
 * @since 6.0.0
 */
@Internal
public final class FormattedValues {

    private FormattedValues() {
    }

    /**
     * @param annotationMetadata the annotation metadata of a method, a property or a parameter
     * @return whether the values that it binds are formatted
     */
    public static boolean isFormatted(AnnotationMetadata annotationMetadata) {
        return annotationMetadata.hasAnnotation(Format.class);
    }

    /**
     * Formats the value of a field: a date, a time or a number, or a list, an array or an
     * {@link Optional} of them.
     *
     * @param value              the value
     * @param annotationMetadata the annotation metadata of the method or the property, with {@link Format},
     *                           and {@link GraphQLFormatLocale} if the format has a locale
     * @param conversionService  the conversion service, which formats dates and times
     * @return the formatted value, a list of them, or {@code null}
     */
    public static @Nullable Object format(@Nullable Object value, AnnotationMetadata annotationMetadata, ConversionService conversionService) {
        return format(value, Formatting.of(annotationMetadata), conversionService);
    }

    /**
     * Formats the value of a field with a format read once: a date, a time or a number, or a
     * list, an array or an {@link Optional} of them.
     *
     * @param value             the value
     * @param formatting        the format
     * @param conversionService the conversion service, which formats dates and times
     * @return the formatted value, a list of them, or {@code null}
     */
    public static @Nullable Object format(@Nullable Object value, Formatting formatting, ConversionService conversionService) {
        if (value == null || value instanceof CharSequence) {
            return value;
        }
        Object present = present(value);
        if (present != value) {
            return format(present, formatting, conversionService);
        }
        if (value instanceof Iterable<?> values) {
            List<Object> formatted = new ArrayList<>();
            for (Object element : values) {
                formatted.add(format(element, formatting, conversionService));
            }
            return formatted;
        }
        if (value.getClass().isArray()) {
            int length = Array.getLength(value);
            List<Object> formatted = new ArrayList<>(length);
            for (int i = 0; i < length; i++) {
                formatted.add(format(Array.get(value, i), formatting, conversionService));
            }
            return formatted;
        }
        if (value instanceof Number number) {
            return formatNumber(number, formatting);
        }
        Argument<String> target = Argument.of(String.class, "value", formatting.annotationMetadata());
        return conversionService.convert(value, ConversionContext.of(target, formatting.locale(), null))
            .orElseThrow(() -> new IllegalStateException("Cannot format " + value.getClass().getName()
                + " with the pattern '" + formatting.pattern() + "'"));
    }

    /**
     * @return the value that an optional holds, or {@code null}, or else the value itself
     */
    private static @Nullable Object present(Object value) {
        return switch (value) {
            case Optional<?> optional -> optional.orElse(null);
            case OptionalInt optional -> optional.isPresent() ? (Object) optional.getAsInt() : null;
            case OptionalLong optional -> optional.isPresent() ? (Object) optional.getAsLong() : null;
            case OptionalDouble optional -> optional.isPresent() ? (Object) optional.getAsDouble() : null;
            default -> value;
        };
    }

    /**
     * Parses the formatted value of an argument or an input field. A value that does not match
     * the format is the client's error, which the converter of arguments reports as a
     * {@link io.micronaut.graphql.GraphQLErrorType#BAD_REQUEST} error that names the argument,
     * with the message of the parse error.
     *
     * @param value             the formatted value
     * @param target            the type to parse it to, with the annotation metadata of {@link Format}
     * @param conversionService the conversion service, which parses dates and times
     * @return the parsed value
     * @throws IllegalArgumentException if the value does not match the format, with the message of
     * the parse error
     */
    static Object parse(CharSequence value, Argument<?> target, ConversionService conversionService) {
        try {
            return parseFormatted(value, target, conversionService);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(message(e), e);
        }
    }

    /**
     * @return the message of the innermost cause of a parse error that has one, such as that of
     * the {@link java.time.format.DateTimeParseException} of a conversion error
     */
    private static String message(Throwable error) {
        String message = error.getMessage();
        for (Throwable cause = error.getCause(); cause != null; cause = cause.getCause()) {
            if (cause.getMessage() != null) {
                message = cause.getMessage();
            }
        }
        return message == null ? "Invalid value" : message;
    }

    private static Object parseFormatted(CharSequence value, Argument<?> target, ConversionService conversionService) {
        Locale configured = locale(target.getAnnotationMetadata());
        Locale locale = configured != null ? configured : Locale.getDefault();
        if (Number.class.isAssignableFrom(target.getWrapperType())) {
            return NumberConversion.convertRequired(parseNumber(value.toString(), target, locale), target, conversionService);
        }
        return conversionService.convertRequired(value, ConversionContext.of(target, locale, null));
    }

    private static Number parseNumber(String text, Argument<?> target, Locale locale) {
        if (text.length() > BuiltInScalars.MAX_LENGTH) {
            throw new IllegalArgumentException("A number has " + BuiltInScalars.MAX_LENGTH + " characters at most");
        }
        Class<?> type = target.getWrapperType();
        String pattern = target.getAnnotationMetadata().stringValue(Format.class).orElse("");
        NumberFormat format = numberFormat(pattern, locale);
        if (format instanceof DecimalFormat decimal && type != Number.class) {
            // every digit, as a long or a double is the nearest one to a number that it cannot hold
            decimal.setParseBigDecimal(true);
        }
        ParsePosition position = new ParsePosition(0);
        Number number = format.parse(text, position);
        if (number == null || position.getIndex() != text.length()) {
            throw new IllegalArgumentException(new ParseException("'" + text + "' does not match the number format '"
                + pattern + "'", position.getErrorIndex() < 0 ? position.getIndex() : position.getErrorIndex()));
        }
        if (type == BigDecimal.class && number instanceof BigDecimal && BuiltInScalars.toBigDecimal(number) == null) {
            throw new IllegalArgumentException("'" + text + "' has more than " + BuiltInScalars.MAX_DIGITS + " digits");
        }
        return number;
    }

    /**
     * Returns an argument whose format annotations reflect {@link GraphQLInputFormat} when present,
     * so an input setter with a different format than its getter parses with its own pattern and locale.
     * The argument keeps its other annotations.
     */
    @SuppressWarnings("java:S1452")
    static Argument<?> inputArgument(Argument<?> argument) {
        AnnotationValue<GraphQLInputFormat> inputFormat = argument.getAnnotationMetadata().getAnnotation(GraphQLInputFormat.class);
        if (inputFormat == null) {
            return argument;
        }
        MutableAnnotationMetadata metadata = MutableAnnotationMetadata.of(argument.getAnnotationMetadata());
        metadata.removeAnnotation(Format.class.getName());
        metadata.removeAnnotation(GraphQLFormatLocale.class.getName());
        metadata.addAnnotation(Format.class.getName(), Map.of(AnnotationMetadata.VALUE_MEMBER, inputFormat.stringValue().orElse("")));
        inputFormat.stringValue("locale").filter(tag -> !tag.isEmpty())
                .ifPresent(tag -> metadata.addAnnotation(GraphQLFormatLocale.class.getName(), Map.of(AnnotationMetadata.VALUE_MEMBER, tag)));
        return Argument.of(argument.getType(), argument.getName(), metadata, argument.getTypeParameters());
    }

    /**
     * @return the argument of the element of a list, an array, an {@link Optional} or an
     * {@link io.micronaut.graphql.InputValue} that a formatted argument binds, with the format of
     * the argument
     */
    @SuppressWarnings("java:S1452") // the type of the element is known only at runtime
    static Argument<?> element(Argument<?> element, Argument<?> container) {
        if (isFormatted(element.getAnnotationMetadata()) || !isFormatted(container.getAnnotationMetadata())) {
            return element;
        }
        return Argument.of(element.getType(), element.getName(), container.getAnnotationMetadata(), element.getTypeParameters());
    }

    private static String formatNumber(Number number, Formatting formatting) {
        // a decimal format writes out every digit of a number such as 1E999999999
        if ((number instanceof BigDecimal || number instanceof BigInteger) && BuiltInScalars.toBigDecimal(number) == null) {
            throw new IllegalStateException("Cannot format a number of more than " + BuiltInScalars.MAX_DIGITS + " digits");
        }
        return numberFormat(formatting.pattern(), formatting.locale()).format(number);
    }

    private static NumberFormat numberFormat(String pattern, Locale locale) {
        return pattern.isEmpty() ? NumberFormat.getInstance(locale) : new DecimalFormat(pattern, DecimalFormatSymbols.getInstance(locale));
    }

    /**
     * @return the locale that {@link GraphQLFormatLocale} sets, or {@code null} for the default
     * one, which is looked up whenever a value is formatted, as it can change
     */
    private static @Nullable Locale locale(AnnotationMetadata annotationMetadata) {
        return annotationMetadata.stringValue(GraphQLFormatLocale.class)
            .filter(tag -> !tag.isEmpty())
            .map(Locale::forLanguageTag)
            .orElse(null);
    }

    /**
     * The format of an element: its {@link Format} and its locale, read once.
     *
     * @param annotationMetadata the annotation metadata of the element, with {@link Format}
     * @param pattern            the pattern of the format
     * @param configuredLocale   the locale that {@link GraphQLFormatLocale} sets, or
     *                           {@code null} for the default one
     */
    public record Formatting(AnnotationMetadata annotationMetadata, String pattern, @Nullable Locale configuredLocale) {

        /**
         * @return the locale of the format: the one {@link GraphQLFormatLocale} sets, or else the
         * default locale as it is now
         */
        public Locale locale() {
            return configuredLocale != null ? configuredLocale : Locale.getDefault();
        }

        /**
         * @param annotationMetadata the annotation metadata of a method, a property or a parameter,
         *                           with {@link Format}, and {@link GraphQLFormatLocale} if the
         *                           format has a locale
         * @return its format, also if it has no {@link Format}
         */
        public static Formatting of(AnnotationMetadata annotationMetadata) {
            return new Formatting(annotationMetadata, annotationMetadata.stringValue(Format.class).orElse(""),
                FormattedValues.locale(annotationMetadata));
        }

        /**
         * @param annotationMetadata the annotation metadata of a property
         * @param fallback           the annotation metadata of the constructor's argument of the
         *                           same name, which is where Kotlin puts the annotations of a
         *                           {@code val} of a primary constructor
         * @return the format of the property, whose own {@link Format} and
         * {@link GraphQLFormatLocale} take precedence over those of the argument, or {@code null}
         * if neither has {@link Format}
         */
        public static @Nullable Formatting of(AnnotationMetadata annotationMetadata, AnnotationMetadata fallback) {
            AnnotationMetadata format = isFormatted(annotationMetadata) ? annotationMetadata
                : isFormatted(fallback) ? fallback : null;
            if (format == null) {
                return null;
            }
            AnnotationMetadata locale = annotationMetadata.hasAnnotation(GraphQLFormatLocale.class) ? annotationMetadata : fallback;
            return new Formatting(format, format.stringValue(Format.class).orElse(""), FormattedValues.locale(locale));
        }
    }
}
