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
package io.micronaut.graphql.processor;

import graphql.language.AstPrinter;
import graphql.language.BooleanValue;
import graphql.language.EnumValue;
import graphql.language.FloatValue;
import graphql.language.IntValue;
import graphql.language.NonNullType;
import graphql.language.StringValue;
import graphql.language.Type;
import graphql.language.TypeName;
import graphql.language.Value;
import io.micronaut.core.bind.annotation.Bindable;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.EnumConstantElement;
import io.micronaut.inject.ast.EnumElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.PropertyElement;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * The default value that {@link Bindable#defaultValue()} gives an input field: on the field, the
 * setter or the parameter of the setter of a property, or on a constructor parameter or record
 * component. The value is the text that Micronaut's conversion service converts to the Java
 * type, as Micronaut Serialization reads it, which becomes a constant GraphQL value of the
 * GraphQL type of the input field.
 *
 * @since 6.0.0
 */
final class BindableDefaults {

    /**
     * The {@code @DefaultValue} of MicroProfile GraphQL, which Micronaut GraphQL for MicroProfile
     * gives as {@code @Bindable} when the default is a simple value.
     */
    private static final String MICROPROFILE_DEFAULT_VALUE = "org.eclipse.microprofile.graphql.DefaultValue";

    private BindableDefaults() {
    }

    /**
     * @param element the element with a default value
     * @return the annotation that the messages name for the default value of the element: the
     * {@code @DefaultValue} of MicroProfile GraphQL, which {@code @Bindable} carries, or else
     * {@code @Bindable}
     */
    static String annotation(Element element) {
        return element.hasAnnotation(MICROPROFILE_DEFAULT_VALUE) ? "@DefaultValue" : "@Bindable";
    }

    /**
     * @param element the constructor parameter or the property of an input field
     * @return the default value of {@code @Bindable} on the element, or for a property on the
     * parameter of its setter, or {@code null} for none
     */
    static @Nullable String of(Element element) {
        Optional<String> value = element.stringValue(Bindable.class, "defaultValue").filter(s -> !s.isEmpty());
        if (value.isEmpty() && element instanceof PropertyElement property) {
            Optional<MethodElement> setter = property.getWriteMethod().filter(m -> m.getParameters().length == 1);
            value = setter.flatMap(m -> m.getParameters()[0].stringValue(Bindable.class, "defaultValue")).filter(s -> !s.isEmpty());
        }
        return value.orElse(null);
    }

    /**
     * Converts the default value of {@code @Bindable} to a constant GraphQL value of the type of
     * the input field: a {@code String}, an {@code ID}, an {@code Int}, a {@code Float}, a
     * {@code Boolean}, the value of an enum, from the name of its Java constant, or a date, a time
     * or a number of a scalar of Micronaut GraphQL, such as {@code Date} or {@code Long}, whatever the
     * build names it.
     *
     * @param raw         the default value
     * @param declared    the Java type of the input field
     * @param graphQLType the GraphQL type of the input field
     * @return the constant GraphQL value
     * @throws IllegalArgumentException if the value is not one of the type, with the reason
     */
    @SuppressWarnings("java:S1452") // the kind of the value depends on the type
    static Value<?> toGraphQLValue(String raw, ClassElement declared, Type<?> graphQLType) {
        Type<?> type = graphQLType instanceof NonNullType nonNull ? nonNull.getType() : graphQLType;
        if (!(type instanceof TypeName named)) {
            throw new IllegalArgumentException("a list has no default value from @Bindable");
        }
        ClassElement javaType = JavaTypes.resolved(unwrap(declared));
        String stripped = raw.strip();
        try {
            return switch (named.getName()) {
                case "String" -> string(raw, javaType);
                case "ID" -> id(raw, stripped, javaType);
                case "Int" -> new IntValue(integer(stripped, javaType));
                case "Float" -> new FloatValue(decimal(stripped, javaType));
                case "Boolean" -> bool(stripped);
                default -> ofJavaType(named.getName(), raw, stripped, javaType);
            };
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("not a " + named.getName() + ": " + e.getMessage());
        }
    }

    /**
     * Reads the default value of a type that is not one of the GraphQL specification. The Java type
     * decides how, as the application can rename the scalars of Micronaut GraphQL, and give one the
     * name of another: the name of the scalar tells only of a Java type without a scalar of its own.
     */
    private static Value<?> ofJavaType(String scalar, String raw, String stripped, ClassElement javaType) {
        if (javaType.isEnum()) {
            return enumValue(stripped, javaType);
        }
        // the name of an array is that of its elements
        return switch (javaType.isArray() ? "" : javaType.getName()) {
            case "java.time.LocalDate" -> temporal(stripped, LocalDate::parse);
            case "java.time.LocalTime" -> temporal(stripped, LocalTime::parse);
            case "java.time.OffsetTime" -> temporal(stripped, OffsetTime::parse);
            case "java.time.LocalDateTime" -> temporal(stripped, LocalDateTime::parse);
            case "java.time.OffsetDateTime" -> temporal(stripped, OffsetDateTime::parse);
            case "java.time.ZonedDateTime" -> temporal(stripped, ZonedDateTime::parse);
            case "java.time.Instant" -> temporal(stripped, Instant::parse);
            case "java.util.UUID" -> id(raw, stripped, javaType);
            case "long", "java.lang.Long", JavaTypes.OPTIONAL_LONG, "java.math.BigInteger" -> new IntValue(integer(stripped, javaType));
            case "java.math.BigDecimal" -> new FloatValue(decimal(stripped, javaType));
            default -> ofScalar(scalar, stripped, javaType);
        };
    }

    private static Value<?> ofScalar(String scalar, String stripped, ClassElement javaType) {
        return switch (scalar) {
            case "Long", "BigInteger" -> new IntValue(integer(stripped, javaType));
            case "BigDecimal" -> new FloatValue(decimal(stripped, javaType));
            case "Date" -> temporal(stripped, LocalDate::parse);
            case "Time" -> temporal(stripped, LocalTime::parse);
            case "LocalDateTime" -> temporal(stripped, LocalDateTime::parse);
            case "DateTime" -> temporal(stripped, OffsetDateTime::parse);
            default -> throw new IllegalArgumentException("the type " + scalar + " has no default value from @Bindable,"
                    + " which gives one to an input field of type String, ID, Int, Float, Boolean, an enum, or a date, time"
                    + " or number scalar of Micronaut GraphQL");
        };
    }

    /**
     * @param raw        the default value
     * @param element    the element with {@code @Bindable}
     * @param coordinate the input field, as {@code Type.field}
     * @param type       the GraphQL type of the input field
     * @param reason     why the value is not one of the type
     * @return the message that fails the build
     */
    static String invalid(String raw, Element element, String coordinate, Type<?> type, IllegalArgumentException reason) {
        return "The default value \"" + raw + "\" of " + annotation(element) + " on " + element.getName() + " is not valid for the input field "
                + coordinate + " of type " + AstPrinter.printAst(type) + ": " + reason.getMessage();
    }

    private static ClassElement unwrap(ClassElement type) {
        return switch (type.getName()) {
            case JavaTypes.OPTIONAL, JavaTypes.INPUT_VALUE -> JavaTypes.elementType(type);
            default -> type;
        };
    }

    private static Value<?> string(String raw, ClassElement javaType) {
        if (isChar(javaType) && raw.length() != 1) {
            throw new IllegalArgumentException("not one character for a " + javaType.getName());
        }
        return new StringValue(raw);
    }

    private static boolean isChar(ClassElement type) {
        return type.getName().equals("char") || type.getName().equals("java.lang.Character");
    }

    private static Value<?> id(String raw, String stripped, ClassElement javaType) {
        if (javaType.getName().equals("java.util.UUID")) {
            try {
                UUID.fromString(stripped);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("not a UUID");
            }
            return new StringValue(stripped);
        }
        if (isIntegral(javaType)) {
            return new StringValue(integer(stripped, javaType).toString());
        }
        return new StringValue(raw);
    }

    private static boolean isIntegral(ClassElement type) {
        return switch (type.getName()) {
            case "byte", "java.lang.Byte", "short", "java.lang.Short", "int", "java.lang.Integer", "long", "java.lang.Long",
                 "java.math.BigInteger", JavaTypes.OPTIONAL_INT, JavaTypes.OPTIONAL_LONG -> true;
            default -> false;
        };
    }

    private static BigInteger integer(String value, ClassElement javaType) {
        BigInteger integer;
        try {
            integer = new BigInteger(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("not an integer");
        }
        long min;
        long max;
        switch (javaType.getName()) {
            case "byte", "java.lang.Byte" -> {
                min = Byte.MIN_VALUE;
                max = Byte.MAX_VALUE;
            }
            case "short", "java.lang.Short" -> {
                min = Short.MIN_VALUE;
                max = Short.MAX_VALUE;
            }
            case "int", "java.lang.Integer", JavaTypes.OPTIONAL_INT -> {
                min = Integer.MIN_VALUE;
                max = Integer.MAX_VALUE;
            }
            case "long", "java.lang.Long", JavaTypes.OPTIONAL_LONG -> {
                min = Long.MIN_VALUE;
                max = Long.MAX_VALUE;
            }
            default -> {
                return integer;
            }
        }
        if (integer.compareTo(BigInteger.valueOf(min)) < 0 || integer.compareTo(BigInteger.valueOf(max)) > 0) {
            throw new IllegalArgumentException("out of the range of a " + javaType.getName());
        }
        return integer;
    }

    private static BigDecimal decimal(String value, ClassElement javaType) {
        BigDecimal decimal;
        try {
            decimal = new BigDecimal(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("not a number");
        }
        boolean isFloat = javaType.getName().equals("float") || javaType.getName().equals("java.lang.Float");
        boolean infinite = isFloat ? Float.isInfinite(decimal.floatValue()) : Double.isInfinite(decimal.doubleValue());
        if (infinite && !javaType.getName().equals("java.math.BigDecimal")) {
            throw new IllegalArgumentException("out of the range of a " + javaType.getName());
        }
        return decimal;
    }

    private static Value<?> bool(String value) {
        if (value.equalsIgnoreCase("true") || value.equalsIgnoreCase("false")) {
            return new BooleanValue(Boolean.parseBoolean(value));
        }
        throw new IllegalArgumentException("not true or false");
    }

    /**
     * @return the value as a string, once the parser has read it
     */
    private static Value<?> temporal(String value, Function<String, TemporalAccessor> parser) {
        parser.apply(value);
        return new StringValue(value);
    }

    private static Value<?> enumValue(String value, ClassElement javaType) {
        if (!(javaType instanceof EnumElement enumElement)) {
            return new EnumValue(value);
        }
        List<String> names = new ArrayList<>();
        for (EnumConstantElement constant : enumElement.elements()) {
            if (constant.getName().equals(value)) {
                return new EnumValue(JavaTypes.graphQLName(constant, constant.getName()));
            }
            names.add(constant.getName());
        }
        throw new IllegalArgumentException("not a constant of " + javaType.getName() + ", whose constants are "
                + String.join(", ", names));
    }
}
