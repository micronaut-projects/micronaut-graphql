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

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.AnnotationValueBuilder;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.format.Format;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.graphql.annotation.GraphQLDescription;
import io.micronaut.graphql.annotation.GraphQLFormatLocale;
import io.micronaut.graphql.annotation.GraphQLInputFormat;
import io.micronaut.graphql.annotation.GraphQLScalar;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.ast.TypedElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Maps {@code @DateFormat} and {@code @NumberFormat} of MicroProfile GraphQL, wherever they are:
 * on a method, a parameter, a field, a getter or a setter or its parameter, or on the type of one
 * of them or of the elements of its list. The value of the element is a {@code String} in the
 * schema, formatted and parsed by Micronaut's {@link Format} with the pattern of the annotation,
 * and in its locale by {@link GraphQLFormatLocale}, and its description is followed by the pattern, as MicroProfile GraphQL
 * describes it. A date or a time without a format, which its GraphQL scalar formats, is described
 * by the format of the scalar, {@code ISO-8601}, the same way.
 *
 * <p>As MicroProfile GraphQL does, it maps {@code @JsonbDateFormat} and {@code @JsonbNumberFormat}
 * of JSON-B the same way, on a method, a parameter, a field, a getter or a setter or its
 * parameter, unless a format of MicroProfile GraphQL formats the same value, which takes
 * precedence. It reads them as Micronaut Serialization maps them, onto the pattern and the locale
 * of its {@code @SerdeConfig}, and so the {@code @JsonFormat} of Jackson too, and formats the value
 * as a date or a number by its type; without Micronaut Serialization, it reads the annotations of
 * JSON-B themselves. A {@code @JsonbDateFormat} without a pattern, or in milliseconds, leaves the
 * value as it is, and so does a format of JSON-B or Jackson on a type that Micronaut does not
 * format with a pattern, such as an {@code Instant}: that is left to Micronaut Serialization, with
 * a warning if the value is one of a {@code @GraphQLApi}. A format of MicroProfile GraphQL on such
 * a type fails the build.</p>
 *
 * @since 6.0.0
 */
@Internal
final class FormatMapping {

    /**
     * The name of {@code @DateFormat}.
     */
    static final String DATE_FORMAT = MicroProfileAnnotationMapper.PACKAGE + "DateFormat";
    /**
     * The name of {@code @NumberFormat}.
     */
    static final String NUMBER_FORMAT = MicroProfileAnnotationMapper.PACKAGE + "NumberFormat";
    /**
     * The annotation that Micronaut Serialization maps the formats of JSON-B and Jackson onto.
     */
    static final String SERDE_CONFIG = "io.micronaut.serde.config.annotation.SerdeConfig";
    /**
     * The name of {@code @JsonbDateFormat}, which Micronaut Serialization replaces, if it is there.
     */
    static final String JSONB_DATE_FORMAT = "jakarta.json.bind.annotation.JsonbDateFormat";
    /**
     * The name of {@code @JsonbNumberFormat}, which Micronaut Serialization replaces, if it is there.
     */
    static final String JSONB_NUMBER_FORMAT = "jakarta.json.bind.annotation.JsonbNumberFormat";

    /**
     * The member of the annotations that has the locale.
     */
    private static final String LOCALE = "locale";
    /**
     * The value of a member of the annotations that is not given.
     */
    private static final String DEFAULT = "##default";
    /**
     * The pattern of {@code @JsonbDateFormat} for a date in milliseconds since the epoch.
     */
    private static final String TIME_IN_MILLIS = "##time-in-millis";
    /**
     * The pattern that Micronaut Serialization gives a {@code @JsonbDateFormat} without one: the
     * description of the formatter of RFC 1123, which is not a pattern.
     */
    private static final String SERDE_DEFAULT_DATE = DateTimeFormatter.RFC_1123_DATE_TIME.toString();

    /**
     * The dates and times that Micronaut formats and parses with a pattern.
     */
    private static final Set<String> DATE_TYPES = Set.of(
        "java.time.LocalDate",
        "java.time.LocalTime",
        "java.time.LocalDateTime",
        "java.time.OffsetDateTime",
        "java.time.OffsetTime",
        "java.time.ZonedDateTime",
        "java.util.Date");

    private static final String DATES =
        "a LocalDate, a LocalTime, a LocalDateTime, an OffsetDateTime, an OffsetTime, a ZonedDateTime or a Date";
    private static final String NUMBERS = "a number (byte, short, int, long, float, double, BigInteger or BigDecimal, or their wrappers)";

    /**
     * The format of the scalars of the dates and times without a format of their own.
     */
    private static final String ISO_8601 = "ISO-8601";

    /**
     * The dates and times that the GraphQL scalars of Micronaut GraphQL format in ISO-8601.
     */
    private static final Set<String> ISO_TYPES = Set.of(
        "java.time.LocalDate",
        "java.time.LocalTime",
        "java.time.LocalDateTime",
        "java.time.OffsetDateTime",
        "java.time.OffsetTime",
        "java.time.ZonedDateTime",
        "java.time.Instant");

    private static final Set<String> NUMBER_TYPES = Set.of(
        "byte", "java.lang.Byte",
        "short", "java.lang.Short",
        "int", "java.lang.Integer",
        "long", "java.lang.Long",
        "float", "java.lang.Float",
        "double", "java.lang.Double",
        "java.math.BigInteger",
        "java.math.BigDecimal");

    private FormatMapping() {
    }

    /**
     * Maps the format of a method or a parameter of a {@code @GraphQLApi}: of its value, or of
     * the elements of its list.
     *
     * @param element a method or a parameter
     * @param context the visitor context
     * @return whether the format, if any, is supported
     */
    static boolean map(Element element, VisitorContext context) {
        ClassElement type = element instanceof MethodElement method ? method.getGenericReturnType()
            : ((ParameterElement) element).getGenericType();
        return map(List.of(element), type, List.of(element), element, true, context);
    }

    /**
     * Maps the format of a property of a model class: on its field, its getter or its setter, or
     * on their types. The annotations are put on one of its elements, so that those of its field
     * and its accessors are not merged, and on the parameter of the constructor that sets it, if
     * any.
     *
     * @param property    the property
     * @param constructor the parameters of the constructor of the class
     * @param graphQL     whether the class is a model of a {@code @GraphQLApi} of the compilation,
     *                    which is warned of a format of JSON-B or Jackson that is not applied
     * @param context     the visitor context
     * @return whether the format, if any, is supported
     */
    static boolean map(PropertyElement property, ParameterElement[] constructor, boolean graphQL, VisitorContext context) {
        List<Element> sources = sources(property);
        List<Element> targets = new ArrayList<>();
        Element at = property.getField().map(Element.class::cast)
            .or(() -> property.getReadMethod())
            .or(() -> property.getWriteMethod())
            .orElse(property);
        targets.add(at);
        for (ParameterElement parameter : constructor) {
            if (parameter.getName().equals(property.getName())) {
                sources.add(parameter);
                targets.add(parameter);
            }
        }
        // before it is described by the format of the object type
        Optional<String> description = description(property);
        if (map(sources, property.getGenericType(), targets, property, graphQL, context)) {
            applySplitInputFormat(property, targets, description.orElse(null));
            return true;
        }
        return false;
    }

    /**
     * When a property's getter and setter declare different {@code @DateFormat} or
     * {@code @NumberFormat} patterns or locales, records the setter's format in
     * {@link GraphQLInputFormat} so input parsing uses it while output formatting keeps the
     * getter's format.
     *
     * @param property    the property
     * @param targets     the elements that have the format of the property
     * @param description the description of the property without a format, if any
     */
    private static void applySplitInputFormat(PropertyElement property, List<Element> targets, @Nullable String description) {
        if (property.getReadMethod().isEmpty() || property.getWriteMethod().isEmpty()
            // mapped already, as the classes of a module are, in each of its annotation processors
            || targets.stream().anyMatch(target -> target.hasDeclaredAnnotation(GraphQLInputFormat.class))) {
            return;
        }
        ClassElement type = IdTypes.leaf(value(property.getGenericType()));
        boolean number = NUMBER_TYPES.contains(type.getName());
        if (!number && !DATE_TYPES.contains(type.getName())) {
            return;
        }
        Optional<AnnotationValue<Annotation>> outFmt = firstFormat(getterSources(property), number);
        Optional<AnnotationValue<Annotation>> inFmt = firstFormat(setterSources(property.getWriteMethod().get()), number);
        if (outFmt.isEmpty() || inFmt.isEmpty()) {
            return;
        }
        String outPattern = given(outFmt.get(), AnnotationMetadata.VALUE_MEMBER).orElse("");
        String outLocale = given(outFmt.get(), LOCALE).orElse("");
        String inPattern = given(inFmt.get(), AnnotationMetadata.VALUE_MEMBER).orElse("");
        String inLocale = given(inFmt.get(), LOCALE).orElse("");
        if (!outPattern.equals(inPattern) || !outLocale.equals(inLocale)) {
            String described = described(description, inPattern, inLocale);
            for (Element target : targets) {
                target.annotate(GraphQLInputFormat.class, builder -> {
                    builder.value(inPattern).member("description", described);
                    if (!inLocale.isEmpty()) {
                        builder.member("locale", inLocale);
                    }
                });
            }
        }
    }

    private static Optional<AnnotationValue<Annotation>> firstFormat(List<Element> sources, boolean number) {
        return declaredFormats(sources).stream().findFirst()
                .or(() -> serializationFormat(sources, number));
    }

    /**
     * @param property a property of a model class
     * @return the elements that may have its format: its field, its getter, and its setter and its parameter
     */
    static List<Element> sources(PropertyElement property) {
        List<Element> sources = new ArrayList<>();
        property.getField().ifPresent(sources::add);
        property.getReadMethod().ifPresent(sources::add);
        property.getWriteMethod().ifPresent(setter -> {
            sources.add(setter);
            sources.addAll(List.of(setter.getParameters()));
        });
        return sources;
    }

    /**
     * @param property  a property of a model class
     * @param parameter the parameter of the constructor that sets it, if any
     * @return the elements that have the format that the input field of a property is parsed with: those
     * of its setter, if both it and the getter have a format, as {@link #applySplitInputFormat} has it, or
     * else all of them
     */
    static List<Element> inputSources(PropertyElement property, @Nullable ParameterElement parameter) {
        MethodElement setter = property.getWriteMethod().orElse(null);
        if (setter != null && property.getReadMethod().isPresent()) {
            boolean number = NUMBER_TYPES.contains(IdTypes.leaf(value(property.getGenericType())).getName());
            if (firstFormat(getterSources(property), number).isPresent() && firstFormat(setterSources(setter), number).isPresent()) {
                return setterSources(setter);
            }
        }
        List<Element> sources = sources(property);
        if (parameter != null) {
            sources.add(parameter);
        }
        return sources;
    }

    /**
     * @return the elements that may have the format of the object type's field: the getter, and the field
     */
    private static List<Element> getterSources(PropertyElement property) {
        List<Element> sources = new ArrayList<>(2);
        property.getReadMethod().ifPresent(sources::add);
        property.getField().ifPresent(sources::add);
        return sources;
    }

    /**
     * @return the elements of a setter that may have its format: its parameter, and itself
     */
    private static List<Element> setterSources(MethodElement setter) {
        List<Element> sources = new ArrayList<>(List.of(setter.getParameters()));
        sources.add(setter);
        return sources;
    }

    /**
     * Reads the format of a value without mapping it, as that of a property of a class that may
     * not have been mapped yet.
     *
     * @param sources the elements that may have the format
     * @param type    the type of the value
     * @return the format that {@link #map} gives the value, or {@code null} for none
     */
    static @Nullable ValueFormat format(List<Element> sources, ClassElement type) {
        String leaf = IdTypes.leaf(type).getName();
        boolean number = NUMBER_TYPES.contains(leaf);
        if (!number && !DATE_TYPES.contains(leaf)) {
            return null;
        }
        return declaredFormats(sources).stream().findFirst()
            .or(() -> serializationFormat(sources, number))
            .map(format -> new ValueFormat(given(format, AnnotationMetadata.VALUE_MEMBER).orElse(""),
                given(format, LOCALE).map(Locale::forLanguageTag).orElse(null)))
            .orElse(null);
    }

    private static boolean map(List<Element> sources, ClassElement type, List<Element> targets, Element describes,
                               boolean graphQL, VisitorContext context) {
        if (targets.stream().anyMatch(target -> target.hasDeclaredAnnotation(Format.class))) {
            // mapped already, as the classes of a module are, in each of its annotation processors
            return true;
        }
        ClassElement leaf = IdTypes.leaf(value(type));
        boolean number = NUMBER_TYPES.contains(leaf.getName());
        List<AnnotationValue<Annotation>> formats = declaredFormats(sources);
        if (!formats.isEmpty()) {
            if (!isSupported(formats, leaf, sources.get(0), context)) {
                return false;
            }
            apply(formats.get(0), sources, targets, describes);
            return true;
        }
        // a format of MicroProfile GraphQL takes precedence over one of JSON-B or Jackson
        Optional<AnnotationValue<Annotation>> format = serializationFormat(sources, number);
        if (format.isEmpty()) {
            describeDefaultFormat(sources, leaf, targets, describes);
        } else if (number || DATE_TYPES.contains(leaf.getName())) {
            apply(format.get(), sources, targets, describes);
        } else if (graphQL) {
            // a type that Micronaut Serialization may format, such as an Instant: left to it, as it is in GraphQL
            context.warn("The format of JSON-B or Jackson of a " + leaf.getName() + " is not applied in GraphQL, which"
                + " formats " + DATES + ", or " + NUMBERS + ", with a pattern: the value keeps its GraphQL type", sources.get(0));
        }
        return true;
    }

    /**
     * @return the formats of MicroProfile GraphQL that the elements declare, or that their types do
     */
    private static List<AnnotationValue<Annotation>> declaredFormats(List<Element> sources) {
        List<AnnotationValue<Annotation>> formats = new ArrayList<>();
        for (Element source : sources) {
            find(source, formats);
            if (source instanceof MethodElement method) {
                // a setter, which its parameter follows, returns nothing or its object, and not the value
                if (method.getParameters().length == 0 || sources.size() == 1) {
                    typeUses(method.getGenericReturnType(), formats);
                }
            } else if (source instanceof TypedElement typed) {
                typeUses(typed.getGenericType(), formats);
            }
        }
        return formats;
    }

    /**
     * Fails the build for formats of MicroProfile GraphQL that do not format a value.
     *
     * @param formats the formats of the value
     * @param leaf    the type of the value, or of the elements of its list
     * @param failAt  the element to fail at
     * @param context the visitor context
     * @return whether the first of the formats formats the value
     */
    private static boolean isSupported(List<AnnotationValue<Annotation>> formats, ClassElement leaf, Element failAt, VisitorContext context) {
        if (formats.stream().map(AnnotationValue::getAnnotationName).distinct().count() > 1) {
            context.fail("@DateFormat and @NumberFormat of MicroProfile GraphQL cannot both format a value", failAt);
            return false;
        }
        AnnotationValue<Annotation> format = formats.get(0);
        boolean date = format.getAnnotationName().equals(DATE_FORMAT);
        if (!(date ? DATE_TYPES : NUMBER_TYPES).contains(leaf.getName())) {
            context.fail("@" + NameUtils.getSimpleName(format.getAnnotationName()) + " of MicroProfile GraphQL formats "
                + (date ? DATES : NUMBERS) + ", or an array, a collection or an Optional of them, not " + leaf.getName(), failAt);
            return false;
        }
        if (date && given(format, AnnotationMetadata.VALUE_MEMBER).isEmpty()) {
            context.fail("@DateFormat of MicroProfile GraphQL needs the pattern of the date or the time", failAt);
            return false;
        }
        return true;
    }

    /**
     * Makes the value of the targets a {@code String} with the pattern and the locale of a format,
     * and describes it by them.
     */
    private static void apply(AnnotationValue<Annotation> format, List<Element> sources, List<Element> targets, Element describes) {
        String pattern = given(format, AnnotationMetadata.VALUE_MEMBER).orElse("");
        Optional<String> locale = given(format, LOCALE);
        for (Element target : targets) {
            target.annotate(Format.class, builder -> builder.value(pattern));
            locale.ifPresent(value -> target.annotate(GraphQLFormatLocale.class, builder -> builder.value(value)));
            target.annotate(GraphQLScalar.class, builder -> builder.value("String"));
        }
        describe(sources, targets, describes, described(null, pattern, locale.orElse("")));
    }

    /**
     * @return the member of a format, unless it is empty or has the default value, as one that is
     * not given does
     */
    private static Optional<String> given(AnnotationValue<Annotation> format, String member) {
        return format.stringValue(member).filter(value -> !value.isEmpty() && !DEFAULT.equals(value));
    }

    /**
     * Describes a date or a time that its GraphQL scalar formats, without a format of its own, by
     * the format of the scalar, as MicroProfile GraphQL describes it: {@value #ISO_8601}, after
     * the description of the element, if any.
     */
    private static void describeDefaultFormat(List<Element> sources, ClassElement leaf, List<Element> targets, Element describes) {
        if (!ISO_TYPES.contains(leaf.getName())
            || sources.stream().anyMatch(source -> source.hasAnnotation(GraphQLScalar.class))) {
            // not a date or a time, or one with a scalar of its own, which may format it otherwise
            return;
        }
        String given = description(describes).orElse("");
        if (given.equals(ISO_8601) || given.endsWith("(" + ISO_8601 + ")")) {
            // described already, as the classes of a module are, in each of its annotation processors
            return;
        }
        describe(sources, targets, describes, ISO_8601);
    }

    /**
     * Puts the description of the format of an element after its own description, if any, on the
     * first of the targets, and removes the description of the other elements, so that the
     * annotations of the field and the accessors of a property are not merged.
     */
    private static void describe(List<Element> sources, List<Element> targets, Element describes, String described) {
        String description = described(description(describes).orElse(null), described);
        if (description.isEmpty()) {
            return;
        }
        for (Element source : sources) {
            source.removeAnnotation(GraphQLDescription.class);
        }
        targets.get(0).annotate(GraphQLDescription.class, builder -> builder.value(description));
    }

    /**
     * @return a description, if any, followed by the parts of a format that are not empty
     */
    private static String described(@Nullable String description, String... format) {
        String formatted = Stream.of(format).filter(value -> !value.isEmpty()).collect(Collectors.joining(" "));
        return description == null ? formatted : description + " (" + formatted + ")";
    }

    /**
     * @return the description of an element, if any: of a method, not that of its class, which its
     * annotations include
     */
    private static Optional<String> description(Element element) {
        AnnotationMetadata annotations = element instanceof MethodElement method ? method.getMethodAnnotationMetadata() : element;
        return annotations.stringValue(GraphQLDescription.class).filter(value -> !value.isEmpty());
    }

    /**
     * The format of a value by JSON-B or Jackson: the pattern and the locale of the
     * {@code @SerdeConfig} that Micronaut Serialization maps their formats onto, or else, without
     * Micronaut Serialization, of {@code @JsonbDateFormat} or {@code @JsonbNumberFormat}.
     *
     * @param sources the elements that may have it
     * @param number  whether the value is a number, which a locale formats without a pattern
     * @return the format, with the pattern as its value and its locale, if any
     */
    private static Optional<AnnotationValue<Annotation>> serializationFormat(List<Element> sources, boolean number) {
        for (Element source : sources) {
            for (String name : List.of(SERDE_CONFIG, JSONB_DATE_FORMAT, JSONB_NUMBER_FORMAT)) {
                Optional<AnnotationValue<Annotation>> format = source.findDeclaredAnnotation(name)
                    .flatMap(declared -> serializationFormat(name, declared, number));
                if (format.isPresent()) {
                    return format;
                }
            }
        }
        return Optional.empty();
    }

    /**
     * @return the format of an annotation of JSON-B or Micronaut Serialization, unless it has none
     * that formats the value: a date without a pattern, or in milliseconds, is left as it is
     */
    private static Optional<AnnotationValue<Annotation>> serializationFormat(String name, AnnotationValue<Annotation> declared, boolean number) {
        String pattern = given(declared, name.equals(SERDE_CONFIG) ? "pattern" : AnnotationMetadata.VALUE_MEMBER).orElse(null);
        Optional<String> locale = given(declared, LOCALE);
        boolean formats = pattern == null
            ? number && locale.isPresent() && !name.equals(JSONB_DATE_FORMAT)
            : !pattern.equals(SERDE_DEFAULT_DATE) && !pattern.equals(TIME_IN_MILLIS);
        if (!formats) {
            return Optional.empty();
        }
        AnnotationValueBuilder<Annotation> format = AnnotationValue.builder(name);
        if (pattern != null) {
            format.value(pattern);
        }
        locale.ifPresent(value -> format.member(LOCALE, value));
        return Optional.of(format.build());
    }

    private static void find(Element element, List<AnnotationValue<Annotation>> formats) {
        for (String name : List.of(DATE_FORMAT, NUMBER_FORMAT)) {
            Optional<AnnotationValue<Annotation>> format = element instanceof ClassElement type
                ? Optional.ofNullable(type.getTypeAnnotationMetadata().getAnnotation(name))
                : element.findDeclaredAnnotation(name);
            format.ifPresent(formats::add);
        }
    }

    /**
     * Finds the formats of a type use, and of the type uses of its elements.
     */
    private static void typeUses(ClassElement type, List<AnnotationValue<Annotation>> formats) {
        find(type, formats);
        if (type.isArray()) {
            typeUses(type.fromArray(), formats);
        } else if (type.isAssignable(Iterable.class) || type.getName().equals("java.util.Optional")
            || type.isAssignable(CompletionStage.class)) {
            type.getFirstTypeArgument().ifPresent(element -> typeUses(element, formats));
        }
    }

    /**
     * @return the type of the value of a method that returns it later, or the type itself
     */
    private static ClassElement value(ClassElement type) {
        if (type.isAssignable(CompletionStage.class)) {
            return type.getFirstTypeArgument().orElse(type);
        }
        return type;
    }

    /**
     * The format of a value.
     *
     * @param pattern the pattern, which is empty for the number format of the locale
     * @param locale  the locale, or {@code null} for the default locale of the application
     */
    record ValueFormat(String pattern, @Nullable Locale locale) {

        /**
         * @param element an argument or an input field whose format has been mapped
         * @return the format that its value is parsed with
         */
        static ValueFormat of(Element element) {
            AnnotationValue<GraphQLInputFormat> input = element.getAnnotation(GraphQLInputFormat.class);
            if (input != null) {
                return new ValueFormat(input.stringValue().orElse(""),
                    input.stringValue(LOCALE).filter(tag -> !tag.isEmpty()).map(Locale::forLanguageTag).orElse(null));
            }
            return new ValueFormat(element.stringValue(Format.class).orElse(""),
                element.stringValue(GraphQLFormatLocale.class).map(Locale::forLanguageTag).orElse(null));
        }
    }
}
