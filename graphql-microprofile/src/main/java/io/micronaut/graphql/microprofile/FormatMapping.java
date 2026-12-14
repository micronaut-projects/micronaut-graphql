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

import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.format.Format;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.graphql.annotation.GraphQLDescription;
import io.micronaut.graphql.annotation.GraphQLFormatLocale;
import io.micronaut.graphql.annotation.GraphQLScalar;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.ast.TypedElement;
import io.micronaut.inject.visitor.VisitorContext;

import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.stream.Stream;

/**
 * Maps {@code @DateFormat} and {@code @NumberFormat} of MicroProfile GraphQL, wherever they are:
 * on a method, a parameter, a field, a getter or a setter or its parameter, or on the type of one
 * of them or of the elements of its list. The value of the element is a {@code String} in the
 * schema, formatted and parsed by Micronaut's {@link Format} with the pattern of the annotation,
 * and in its locale by {@link GraphQLFormatLocale}, and its description is followed by the pattern, as MicroProfile GraphQL
 * describes it.
 *
 * <p>As MicroProfile GraphQL does, it maps {@code @JsonbDateFormat} and {@code @JsonbNumberFormat}
 * of JSON-B the same way, on a method, a parameter, a field, a getter or a setter or its
 * parameter, unless a format of MicroProfile GraphQL formats the same value, which takes
 * precedence. A {@code @JsonbDateFormat} without a pattern, or in milliseconds, leaves the value
 * as it is.</p>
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
     * The name that {@code @JsonbDateFormat} is kept under.
     */
    static final String JSONB_DATE_FORMAT = JsonbFormatMapper.DateFormat.KEPT;
    /**
     * The name that {@code @JsonbNumberFormat} is kept under.
     */
    static final String JSONB_NUMBER_FORMAT = JsonbFormatMapper.NumberFormat.KEPT;

    /**
     * The value of a member of the annotations that is not given.
     */
    private static final String DEFAULT = "##default";
    /**
     * The pattern of {@code @JsonbDateFormat} for a date in milliseconds since the epoch.
     */
    private static final String TIME_IN_MILLIS = "##time-in-millis";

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
        return map(List.of(element), type, List.of(element), element, context);
    }

    /**
     * Maps the format of a property of a model class: on its field, its getter or its setter, or
     * on their types. The annotations are put on one of its elements, so that those of its field
     * and its accessors are not merged, and on the parameter of the constructor that sets it, if
     * any.
     *
     * @param property    the property
     * @param constructor the parameters of the constructor of the class
     * @param context     the visitor context
     * @return whether the format, if any, is supported
     */
    static boolean map(PropertyElement property, ParameterElement[] constructor, VisitorContext context) {
        List<Element> sources = new ArrayList<>();
        property.getField().ifPresent(sources::add);
        property.getReadMethod().ifPresent(sources::add);
        property.getWriteMethod().ifPresent(setter -> {
            sources.add(setter);
            sources.addAll(List.of(setter.getParameters()));
        });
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
        return map(sources, property.getGenericType(), targets, property, context);
    }

    private static boolean map(List<Element> sources, ClassElement type, List<Element> targets, Element describes,
                               VisitorContext context) {
        if (targets.stream().anyMatch(target -> target.hasDeclaredAnnotation(Format.class))) {
            // mapped already, as the classes of a module are, in each of its annotation processors
            return true;
        }
        List<AnnotationValue<Annotation>> formats = new ArrayList<>();
        for (Element source : sources) {
            find(source, formats);
            if (source instanceof MethodElement method && method.getParameters().length == 0) {
                typeUses(method.getGenericReturnType(), formats);
            } else if (source instanceof TypedElement typed && !(source instanceof MethodElement)) {
                typeUses(typed.getGenericType(), formats);
            }
        }
        boolean jsonb = formats.isEmpty();
        if (jsonb) {
            // a format of MicroProfile GraphQL takes precedence over one of JSON-B
            for (Element source : sources) {
                if (!(source instanceof ClassElement)) {
                    for (String name : List.of(JSONB_DATE_FORMAT, JSONB_NUMBER_FORMAT)) {
                        source.findDeclaredAnnotation(name).ifPresent(formats::add);
                    }
                }
            }
            formats.removeIf(format -> format.getAnnotationName().equals(JSONB_DATE_FORMAT)
                && format.stringValue().filter(pattern -> !DEFAULT.equals(pattern) && !TIME_IN_MILLIS.equals(pattern)).isEmpty());
        }
        if (formats.isEmpty()) {
            return true;
        }
        Element failAt = sources.get(0);
        String of = jsonb ? " of JSON-B" : " of MicroProfile GraphQL";
        if (formats.stream().map(AnnotationValue::getAnnotationName).distinct().count() > 1) {
            context.fail(jsonb ? "@JsonbDateFormat and @JsonbNumberFormat of JSON-B cannot both format a value"
                : "@DateFormat and @NumberFormat of MicroProfile GraphQL cannot both format a value", failAt);
            return false;
        }
        AnnotationValue<Annotation> format = formats.get(0);
        boolean date = format.getAnnotationName().equals(DATE_FORMAT) || format.getAnnotationName().equals(JSONB_DATE_FORMAT);
        String simpleName = "@" + NameUtils.getSimpleName(format.getAnnotationName());
        ClassElement leaf = IdTypes.leaf(value(type));
        if (!(date ? DATE_TYPES : NUMBER_TYPES).contains(leaf.getName())) {
            context.fail(simpleName + of + " formats " + (date
                ? "a LocalDate, a LocalTime, a LocalDateTime, an OffsetDateTime, an OffsetTime, a ZonedDateTime or a Date"
                : "a number (byte, short, int, long, float, double, BigInteger or BigDecimal, or their wrappers)")
                + ", or an array, a collection or an Optional of them, not " + leaf.getName(), failAt);
            return false;
        }
        String pattern = format.stringValue().filter(value -> !DEFAULT.equals(value)).orElse("");
        String locale = format.stringValue("locale").filter(value -> !DEFAULT.equals(value) && !value.isEmpty()).orElse(null);
        if (date && pattern.isEmpty()) {
            context.fail("@DateFormat of MicroProfile GraphQL needs the pattern of the date or the time", failAt);
            return false;
        }
        String described = Stream.of(pattern, locale).filter(value -> value != null && !value.isEmpty())
            .reduce((a, b) -> a + " " + b).orElse("");
        String description = describes.stringValue(GraphQLDescription.class).filter(value -> !value.isEmpty())
            .map(value -> value + " (" + described + ")")
            .orElse(described);
        for (Element target : targets) {
            target.annotate(Format.class, builder -> builder.value(pattern));
            if (locale != null) {
                target.annotate(GraphQLFormatLocale.class, builder -> builder.value(locale));
            }
            target.annotate(GraphQLScalar.class, builder -> builder.value("String"));
        }
        if (!description.isEmpty()) {
            for (Element source : sources) {
                if (!(source instanceof ClassElement)) {
                    source.removeAnnotation(GraphQLDescription.class);
                }
            }
            targets.get(0).annotate(GraphQLDescription.class, builder -> builder.value(description));
        }
        return true;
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
}
