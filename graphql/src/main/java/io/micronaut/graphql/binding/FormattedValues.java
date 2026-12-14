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
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.ConversionContext;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.convert.format.Format;
import io.micronaut.core.type.Argument;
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
import java.util.Optional;

/**
 * Formats the values of the fields, and parses those of the arguments and input fields, whose
 * method, property or parameter has Micronaut's {@link Format}: the field or the argument is a
 * {@code String} in the schema, which the conversion service formats a date or a time into with
 * the pattern, and a number with a {@link DecimalFormat} of the pattern. The elements of a list
 * are formatted one by one.
 *
 * <p>The locale is that of the {@code locale} member of {@code @Format}, which the module of
 * MicroProfile GraphQL gives it for the locale of {@code @DateFormat} and {@code @NumberFormat},
 * else the default locale. A number format with an empty pattern is the number format of the
 * locale.</p>
 *
 * @since 6.0.0
 */
@Internal
public final class FormattedValues {

    /**
     * The member of {@link Format} that the locale of the format is given in, as a language tag.
     */
    public static final String LOCALE_MEMBER = "locale";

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
     * @param annotationMetadata the annotation metadata of the method or the property, with {@link Format}
     * @param conversionService  the conversion service, which formats dates and times
     * @return the formatted value, a list of them, or {@code null}
     */
    public static @Nullable Object format(@Nullable Object value, AnnotationMetadata annotationMetadata, ConversionService conversionService) {
        if (value == null || value instanceof CharSequence) {
            return value;
        }
        if (value instanceof Optional<?> optional) {
            return format(optional.orElse(null), annotationMetadata, conversionService);
        }
        if (value instanceof Iterable<?> values) {
            List<Object> formatted = new ArrayList<>();
            for (Object element : values) {
                formatted.add(format(element, annotationMetadata, conversionService));
            }
            return formatted;
        }
        if (value.getClass().isArray()) {
            int length = Array.getLength(value);
            List<Object> formatted = new ArrayList<>(length);
            for (int i = 0; i < length; i++) {
                formatted.add(format(Array.get(value, i), annotationMetadata, conversionService));
            }
            return formatted;
        }
        String pattern = annotationMetadata.stringValue(Format.class).orElse("");
        Locale locale = locale(annotationMetadata);
        if (value instanceof Number number) {
            return numberFormat(pattern, locale).format(number);
        }
        Argument<String> target = Argument.of(String.class, "value", annotationMetadata);
        return conversionService.convert(value, ConversionContext.of(target, locale, null))
            .orElseThrow(() -> new IllegalStateException("Cannot format " + value.getClass().getName()
                + " with the pattern '" + pattern + "'"));
    }

    /**
     * Parses the formatted value of an argument or an input field.
     *
     * @param value             the formatted value
     * @param target            the type to parse it to, with the annotation metadata of {@link Format}
     * @param conversionService the conversion service, which parses dates and times
     * @return the parsed value
     */
    static Object parse(CharSequence value, Argument<?> target, ConversionService conversionService) {
        AnnotationMetadata annotationMetadata = target.getAnnotationMetadata();
        Locale locale = locale(annotationMetadata);
        Class<?> type = target.getWrapperType();
        if (Number.class.isAssignableFrom(type)) {
            String pattern = annotationMetadata.stringValue(Format.class).orElse("");
            NumberFormat format = numberFormat(pattern, locale);
            if (format instanceof DecimalFormat decimal && (type == BigDecimal.class || type == BigInteger.class)) {
                decimal.setParseBigDecimal(true);
            }
            String text = value.toString();
            ParsePosition position = new ParsePosition(0);
            Number number = format.parse(text, position);
            if (number == null || position.getIndex() != text.length()) {
                throw new IllegalArgumentException(new ParseException("'" + text + "' does not match the number format '"
                    + pattern + "'", position.getErrorIndex() < 0 ? position.getIndex() : position.getErrorIndex()));
            }
            return conversionService.convertRequired(number, target);
        }
        return conversionService.convertRequired(value, ConversionContext.of(target, locale, null));
    }

    /**
     * @return the argument of the element of a list, an array or an {@link Optional} that a
     * formatted argument binds, with the format of the argument
     */
    static Argument<?> element(Argument<?> element, Argument<?> container) {
        if (isFormatted(element.getAnnotationMetadata()) || !isFormatted(container.getAnnotationMetadata())) {
            return element;
        }
        return Argument.of(element.getType(), element.getName(), container.getAnnotationMetadata(), element.getTypeParameters());
    }

    private static NumberFormat numberFormat(String pattern, Locale locale) {
        return pattern.isEmpty() ? NumberFormat.getInstance(locale) : new DecimalFormat(pattern, DecimalFormatSymbols.getInstance(locale));
    }

    private static Locale locale(AnnotationMetadata annotationMetadata) {
        return annotationMetadata.stringValue(Format.class, LOCALE_MEMBER)
            .filter(tag -> !tag.isEmpty())
            .map(Locale::forLanguageTag)
            .orElseGet(Locale::getDefault);
    }
}
