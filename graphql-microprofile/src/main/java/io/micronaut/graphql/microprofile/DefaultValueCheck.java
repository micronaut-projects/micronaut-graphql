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
package io.micronaut.graphql.microprofile;

import io.micronaut.annotation.processing.visitor.JavaVisitorContext;
import io.micronaut.core.convert.format.Format;
import io.micronaut.graphql.annotation.GraphQLScalar;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.TypedElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.text.NumberFormat;
import java.text.ParseException;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalQuery;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Checks that the application can read a default value as the type of its argument or input field:
 * that a number is in the range of its Java type, which GraphQL has no scalar for a {@code byte}
 * or a {@code short} to check, and that a date, a time or a UUID parses, in its format if it has
 * one, or else as its scalar and Micronaut's conversion service read it. A value that a custom scalar reads is left alone, as only the
 * application knows what the scalar takes, and so is a formatted value that the default locale of
 * the application decides about.
 *
 * @param strings whether the value, or each element of its list, is a {@code String} in the schema
 * @param custom  whether a scalar of its own reads the value
 * @param format  the format of the value, if it has one
 * @param scalars the Java types that the build maps to custom scalars
 * @since 6.0.0
 */
record DefaultValueCheck(boolean strings, boolean custom, FormatMapping.@Nullable ValueFormat format, Set<String> scalars) {

    /**
     * The option of the annotation processor of Micronaut GraphQL that maps Java types to scalars.
     */
    private static final String SCALARS_OPTION = "micronaut.graphql.schema.scalars";
    /**
     * The bits of the integer types, without that of the sign.
     */
    private static final Map<String, Integer> INTEGER_BITS = Map.of(
        "byte", Byte.SIZE - 1, "java.lang.Byte", Byte.SIZE - 1,
        "short", Short.SIZE - 1, "java.lang.Short", Short.SIZE - 1,
        "int", Integer.SIZE - 1, "java.lang.Integer", Integer.SIZE - 1,
        "long", Long.SIZE - 1, "java.lang.Long", Long.SIZE - 1,
        "java.math.BigInteger", Integer.MAX_VALUE);
    /**
     * The most digits of a number, and its largest scale, as the scalars of Micronaut GraphQL limit them.
     */
    private static final int MAX_DIGITS = 1000;
    /**
     * The most characters of a formatted number, as Micronaut GraphQL limits them.
     */
    private static final int MAX_LENGTH = MAX_DIGITS + 16;
    /**
     * The dates and times that the scalars of Micronaut GraphQL read. All those with a zone or an
     * offset have the {@code DateTime} scalar, which takes an offset and no name of a zone.
     */
    private static final Map<String, Temporal> TEMPORALS = Map.of(
        "java.time.LocalDate", new Temporal(DateTimeFormatter.ISO_LOCAL_DATE, LocalDate::from),
        "java.time.LocalTime", new Temporal(DateTimeFormatter.ISO_LOCAL_TIME, LocalTime::from),
        "java.time.OffsetTime", new Temporal(DateTimeFormatter.ISO_OFFSET_TIME, OffsetTime::from),
        "java.time.LocalDateTime", new Temporal(DateTimeFormatter.ISO_LOCAL_DATE_TIME, LocalDateTime::from),
        "java.time.OffsetDateTime", new Temporal(DateTimeFormatter.ISO_OFFSET_DATE_TIME, OffsetDateTime::from),
        "java.time.ZonedDateTime", new Temporal(DateTimeFormatter.ISO_OFFSET_DATE_TIME, ZonedDateTime::from),
        "java.time.Instant", new Temporal(DateTimeFormatter.ISO_OFFSET_DATE_TIME, Instant::from));
    /**
     * What a locale decides about in the pattern of a date or a time: the names of its months, days,
     * eras, times of day and zones, and its weeks.
     */
    private static final Pattern LOCALIZED_DATE = Pattern.compile("[GEecaBYwWvzOQq]|[ML]{3,}|Z{4}");
    /**
     * A text with one run of digits, which is the same number in every locale.
     */
    private static final Pattern ONE_NUMBER = Pattern.compile("\\D*\\d+\\D*");

    /**
     * @param element the argument or the input field, whose format has been mapped
     * @param context the visitor context
     * @return the check of its default value
     */
    static DefaultValueCheck of(TypedElement element, VisitorContext context) {
        boolean strings = "String".equals(element.stringValue(GraphQLScalar.class).orElse(null));
        FormatMapping.ValueFormat format = strings && element.hasAnnotation(Format.class) ? FormatMapping.ValueFormat.of(element) : null;
        Set<String> scalars = customScalars(context);
        return new DefaultValueCheck(strings,
            element.hasAnnotation(GraphQLScalar.class) || scalars.contains(element.getGenericType().getName()), format, scalars);
    }

    /**
     * @param type    the type of an input field of the object that is the default value
     * @param sources the elements that may have its annotations
     * @return the check of the value of the input field
     */
    DefaultValueCheck field(ClassElement type, List<Element> sources) {
        return new DefaultValueCheck(false,
            sources.stream().anyMatch(source -> source.hasAnnotation(GraphQLScalar.class)) || scalars.contains(type.getName()),
            FormatMapping.format(sources, type), scalars);
    }

    /**
     * @param text the text of a value
     * @param type the type of the value
     * @return the text, without the whitespace around a date, a time or a UUID that has no format
     * @throws IllegalArgumentException if the application cannot read it, with the reason
     */
    String text(String text, ClassElement type) {
        Temporal temporal = TEMPORALS.get(type.getName());
        if (format != null) {
            if (temporal != null) {
                checkFormattedDate(text, type, temporal, format);
            } else if ("java.util.Date".equals(type.getName())) {
                checkFormattedLegacyDate(text, format);
            } else if (DefaultValueConverter.isNumberScalar(type)) {
                checkFormattedNumber(text, type, format);
            }
            return text;
        }
        if (isCustom(type)) {
            return text;
        }
        String stripped = text.strip();
        if (temporal != null) {
            parse(stripped, temporal.iso(), temporal.query(), " is not an ISO-8601 " + type.getSimpleName());
            return stripped;
        }
        if ("java.util.UUID".equals(type.getName())) {
            checkUuid(stripped);
            return stripped;
        }
        return text;
    }

    /**
     * @param number the text of a number, as GraphQL and JSON write it
     * @param type   the type of the value
     * @return the text, without a fraction or an exponent for an integer
     * @throws IllegalArgumentException if the application cannot read it, with the reason
     */
    String number(String number, ClassElement type) {
        if (format != null) {
            return text(number, type);
        }
        if (isCustom(type)) {
            return number;
        }
        if (INTEGER_BITS.containsKey(type.getName())) {
            return integer(number, new BigDecimal(number), type).toString();
        }
        if (DefaultValueConverter.isNumberScalar(type)) {
            checkDecimal(number, new BigDecimal(number), type);
        }
        return number;
    }

    private boolean isCustom(ClassElement type) {
        return custom || scalars.contains(type.getName()) || type.hasAnnotation(GraphQLScalar.class)
            || type.getTypeAnnotationMetadata().hasAnnotation(GraphQLScalar.class);
    }

    private static void checkUuid(String text) {
        try {
            UUID.fromString(text);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(text + " is not a UUID", e);
        }
    }

    /**
     * Reads a date or a time as the application does, with the pattern and the locale of its
     * format, unless the default locale of the application, which is not known here, decides about it.
     */
    private static void checkFormattedDate(String text, ClassElement type, Temporal temporal, FormatMapping.ValueFormat format) {
        Locale locale = format.locale();
        if (locale == null && isLocalized(format)) {
            return;
        }
        String reason = notParsed(type.getSimpleName(), format);
        DateTimeFormatter formatter;
        try {
            formatter = DateTimeFormatter.ofPattern(format.pattern(), locale == null ? Locale.ROOT : locale);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(text + reason + ": " + e.getMessage(), e);
        }
        parse(text, formatter, temporal.query(), reason);
    }

    /**
     * Reads a {@code java.util.Date} as the conversion service of Micronaut does, which is lenient,
     * and takes any text after the date.
     */
    private static void checkFormattedLegacyDate(String text, FormatMapping.ValueFormat format) {
        Locale locale = format.locale();
        if (locale == null && isLocalized(format)) {
            return;
        }
        try {
            new SimpleDateFormat(format.pattern(), locale == null ? Locale.ROOT : locale).parse(text);
        } catch (ParseException | IllegalArgumentException e) {
            throw new IllegalArgumentException(text + notParsed("Date", format), e);
        }
    }

    /**
     * @return whether a locale decides about the pattern, outside of its quoted text
     */
    private static boolean isLocalized(FormatMapping.ValueFormat format) {
        return LOCALIZED_DATE.matcher(format.pattern().replaceAll("'[^']*'", "")).find();
    }

    private static String notParsed(String type, FormatMapping.ValueFormat format) {
        return " does not parse as " + type + " in the format '" + format.pattern() + "'";
    }

    private static void parse(String text, DateTimeFormatter formatter, TemporalQuery<?> query, String reason) {
        try {
            formatter.parse(text, query);
        } catch (DateTimeException e) {
            throw new IllegalArgumentException(text + reason, e);
        }
    }

    /**
     * Reads a number as the application does, with the pattern and the locale of its format. In
     * the default locale of the application, which is not known here, only a text with one run of
     * digits is certain to be the number it is in any other.
     */
    private static void checkFormattedNumber(String text, ClassElement type, FormatMapping.ValueFormat format) {
        if (text.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("a formatted number has " + MAX_LENGTH + " characters at most");
        }
        Locale locale = format.locale();
        if (locale == null && !ONE_NUMBER.matcher(text).matches()) {
            return;
        }
        Locale symbols = locale == null ? Locale.ROOT : locale;
        NumberFormat numberFormat = format.pattern().isEmpty() ? NumberFormat.getInstance(symbols)
            : new DecimalFormat(format.pattern(), DecimalFormatSymbols.getInstance(symbols));
        if (numberFormat instanceof DecimalFormat decimalFormat) {
            decimalFormat.setParseBigDecimal(true);
        }
        ParsePosition position = new ParsePosition(0);
        if (numberFormat.parse(text, position) instanceof BigDecimal decimal && position.getIndex() == text.length()) {
            checkParsedNumber(text, decimal, type);
        } else if (locale != null) {
            throw new IllegalArgumentException(text + " does not match the number format '" + format.pattern() + "'");
        }
    }

    private static void checkParsedNumber(String text, BigDecimal number, ClassElement type) {
        if (!INTEGER_BITS.containsKey(type.getName())) {
            checkDecimal(text, number, type);
            return;
        }
        integer(text, number, type);
        if ("java.math.BigInteger".equals(type.getName())) {
            // its text is parsed as a decimal, whose digits count with those of its fraction
            checkDigits(text, number);
        }
    }

    private static BigInteger integer(String text, BigDecimal number, ClassElement type) {
        if ((long) number.precision() - number.scale() > MAX_DIGITS) {
            throw outOfRange(text, type);
        }
        BigInteger integer;
        try {
            integer = number.toBigIntegerExact();
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException(text + " is not an integer", e);
        }
        if (integer.bitLength() > INTEGER_BITS.get(type.getName())) {
            throw outOfRange(text, type);
        }
        return integer;
    }

    private static void checkDecimal(String text, BigDecimal number, ClassElement type) {
        if ("java.math.BigDecimal".equals(type.getName())) {
            checkDigits(text, number);
        }
        boolean infinite = switch (type.getName()) {
            case "float", "java.lang.Float" -> Float.isInfinite(number.floatValue());
            case "double", "java.lang.Double" -> Double.isInfinite(number.doubleValue());
            default -> false;
        };
        if (infinite) {
            throw outOfRange(text, type);
        }
    }

    private static void checkDigits(String text, BigDecimal number) {
        if (number.precision() > MAX_DIGITS || Math.abs((long) number.scale()) > MAX_DIGITS) {
            throw new IllegalArgumentException(text + " has more than " + MAX_DIGITS + " digits");
        }
    }

    private static IllegalArgumentException outOfRange(String text, ClassElement type) {
        return new IllegalArgumentException(text + " is out of the range of " + type.getSimpleName());
    }

    /**
     * @return the types of the option, which lists them as {@code fully.qualified.Type=ScalarName}
     */
    private static Set<String> customScalars(VisitorContext context) {
        String option = context.getLanguage() == VisitorContext.Language.JAVA
            ? Javac.option(context) : context.getOptions().get(SCALARS_OPTION);
        if (option == null) {
            return Set.of();
        }
        return Arrays.stream(option.split(",")).map(entry -> entry.split("=", 2)[0].strip()).collect(Collectors.toSet());
    }

    /**
     * How a date or a time without a format is read.
     *
     * @param iso   the format of its scalar
     * @param query the type of the date or the time
     */
    private record Temporal(DateTimeFormatter iso, TemporalQuery<?> query) {
    }

    /**
     * Loaded only in javac, which puts Micronaut's Java visitor on the path. The options of the
     * visitor context there include system properties, which another compilation of the same JVM may set.
     */
    private static final class Javac {

        private Javac() {
        }

        static @Nullable String option(VisitorContext context) {
            return context instanceof JavaVisitorContext javaContext
                ? javaContext.getProcessingEnv().getOptions().get(SCALARS_OPTION) : context.getOptions().get(SCALARS_OPTION);
        }
    }
}
