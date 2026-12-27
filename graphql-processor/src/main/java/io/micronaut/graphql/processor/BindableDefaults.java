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
     * The length of the longest number that the parser of GraphQL Java reads.
     */
    static final int MAX_LITERAL = 100;

    /**
     * The {@code @DefaultValue} of MicroProfile GraphQL, which Micronaut GraphQL for MicroProfile
     * gives as {@code @Bindable} when the default is a simple value.
     */
    private static final String MICROPROFILE_DEFAULT_VALUE = "org.eclipse.microprofile.graphql.DefaultValue";

    /**
     * The most digits, and the largest scale, that a number scalar of Micronaut GraphQL reads.
     */
    private static final int MAX_DIGITS = 1000;

    /**
     * The length of the longest string that a number scalar of Micronaut GraphQL reads.
     */
    private static final int MAX_LENGTH = MAX_DIGITS + 16;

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
     * <p>The scalar that the application wires under the name of the type has to read the value, so
     * that scalar decides, and not the Java type: a converter of the application can make a
     * {@code LocalDateTime} of a {@code Date}. {@link #renamed} tells where the name may be that of
     * the scalar of the Java type instead.</p>
     *
     * @param raw         the default value
     * @param element     the element of the input field, which can name a scalar for its type
     * @param declared    the Java type of the input field
     * @param graphQLType the GraphQL type of the input field
     * @param scalars     the scalars that annotations and build options map Java types to
     * @return the constant GraphQL value
     * @throws IllegalArgumentException if the value is not one of the type, with the reason
     */
    @SuppressWarnings("java:S1452") // the kind of the value depends on the type
    static Value<?> toGraphQLValue(String raw, Element element, ClassElement declared, Type<?> graphQLType, ScalarTypes scalars) {
        Type<?> type = graphQLType instanceof NonNullType nonNull ? nonNull.getType() : graphQLType;
        if (!(type instanceof TypeName named)) {
            throw new IllegalArgumentException("a list has no default value from @Bindable");
        }
        String scalar = named.getName();
        ClassElement javaType = JavaTypes.resolved(JavaTypes.unwrapInput(declared));
        try {
            return read(scalar, raw, javaType);
        } catch (IllegalArgumentException e) {
            String renamed = renamed(scalar, javaType, scalars.maps(scalar, element, declared));
            if (renamed == null) {
                throw e;
            }
            return read(renamed, raw, javaType);
        }
    }

    /**
     * Finds the scalar of Micronaut GraphQL that the application may have given another name. The
     * build cannot see that setting, only what follows from it: a name that no scalar of Micronaut
     * GraphQL has, or a date, a time or a number that an annotation or a build option maps to one of
     * another kind, whose name is then free. A number that is mapped to another number scalar is
     * taken for one of that scalar, as every number scalar gives a number.
     *
     * @param scalar   the name of the scalar of the input field
     * @param javaType the Java type of the input field
     * @param mapped   whether an annotation or a build option maps the Java type to the scalar
     * @return the built-in name of the scalar of the Java type, or {@code null} if the scalar of the
     * input field is not that one under another name
     */
    private static @Nullable String renamed(String scalar, ClassElement javaType, boolean mapped) {
        // the name of an array is that of its elements
        String own = javaType.isArray() ? null : ScalarTypes.scalarName(javaType);
        if (own == null || own.equals(scalar) || ScalarTypes.isBuiltIn(scalar)) {
            return null;
        }
        boolean number = ScalarChecks.NUMBERS.contains(own);
        if (!number && !ScalarChecks.TEMPORALS.contains(own) && !isUuid(javaType)) {
            return null;
        }
        if (number && ScalarChecks.NUMBERS.contains(scalar)) {
            return null;
        }
        boolean free = !ScalarChecks.NUMBERS.contains(scalar) && !ScalarChecks.TEMPORALS.contains(scalar);
        return mapped || free ? own : null;
    }

    private static Value<?> read(String scalar, String raw, ClassElement javaType) {
        String stripped = raw.strip();
        return switch (scalar) {
            case "String" -> string(raw, javaType);
            case "ID" -> id(raw, stripped, javaType);
            case "Int", "Long", "BigInteger" -> integer(scalar, new BigDecimal(integer(stripped, javaType)), javaType);
            case ScalarTypes.FLOAT, "BigDecimal" -> number(scalar, stripped, javaType);
            case "Boolean" -> bool(stripped);
            case "Date" -> temporal(stripped, LocalDate.class, LocalDate::parse);
            case "Time" -> javaType.getName().equals("java.time.OffsetTime")
                    ? temporal(stripped, OffsetTime.class, OffsetTime::parse) : temporal(stripped, LocalTime.class, LocalTime::parse);
            case "LocalDateTime" -> temporal(stripped, LocalDateTime.class, LocalDateTime::parse);
            case "DateTime" -> dateTime(stripped, javaType);
            default -> {
                if (javaType.isEnum()) {
                    yield enumValue(stripped, javaType);
                }
                throw new IllegalArgumentException("the type " + scalar + " has no default value from @Bindable,"
                        + " which gives one to an input field of type String, ID, Int, Float, Boolean, an enum, or a date, time"
                        + " or number scalar of Micronaut GraphQL");
            }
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
        if (isUuid(javaType)) {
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

    private static boolean isUuid(ClassElement type) {
        return type.getName().equals("java.util.UUID");
    }

    private static boolean isIntegral(ClassElement type) {
        return switch (type.getName()) {
            case "byte", "java.lang.Byte", "short", "java.lang.Short", "int", "java.lang.Integer", "long", "java.lang.Long",
                 "java.math.BigInteger" -> true;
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
        return inRange(integer, javaType);
    }

    private static BigInteger inRange(BigInteger integer, ClassElement javaType) {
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
            case "int", "java.lang.Integer" -> {
                min = Integer.MIN_VALUE;
                max = Integer.MAX_VALUE;
            }
            case "long", "java.lang.Long" -> {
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

    /**
     * @return the value as a decimal number, or as an integer if it is one for a Java type of integers:
     * the scalar can be {@code Long} under another name, which reads no other literal
     */
    private static Value<?> number(String scalar, String value, ClassElement javaType) {
        BigDecimal decimal = decimal(scalar, value, javaType);
        BigDecimal stripped = decimal.stripTrailingZeros();
        if (isIntegral(javaType) && stripped.scale() <= 0) {
            return integer(scalar, stripped, javaType);
        }
        if (!scalar.equals(ScalarTypes.FLOAT) && !isInLimits(decimal)) {
            throw new IllegalArgumentException("a number of more than " + MAX_DIGITS + " digits, or with a larger exponent");
        }
        return decimal.toString().length() <= MAX_LITERAL ? new FloatValue(decimal) : longNumber(scalar, decimal, decimal.toString());
    }

    private static Value<?> integer(String scalar, BigDecimal value, ClassElement javaType) {
        // before an exponent such as 1e999999999 is expanded to a billion digits
        if ((long) value.precision() - value.scale() > MAX_DIGITS) {
            throw new IllegalArgumentException("an integer of more than " + MAX_DIGITS + " digits");
        }
        BigInteger integer = inRange(value.toBigIntegerExact(), javaType);
        if (scalar.equals("Int") && integer.bitLength() >= Integer.SIZE || scalar.equals("Long") && integer.bitLength() >= Long.SIZE) {
            throw new IllegalArgumentException("out of the range of the type " + scalar);
        }
        return integer.toString().length() <= MAX_LITERAL ? new IntValue(integer) : longNumber(scalar, value, integer.toString());
    }

    /**
     * @return a number that is too long for a literal as a string, which every number scalar of Micronaut
     * GraphQL reads, whatever its name; GraphQL Java reads a {@code Float} from a literal only, as a double
     */
    private static Value<?> longNumber(String scalar, BigDecimal value, String text) {
        return scalar.equals(ScalarTypes.FLOAT) ? new FloatValue(BigDecimal.valueOf(value.doubleValue())) : new StringValue(text);
    }

    private static BigDecimal decimal(String scalar, String value, ClassElement javaType) {
        BigDecimal decimal;
        try {
            decimal = new BigDecimal(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("not a number");
        }
        boolean infinite = switch (javaType.getName()) {
            case "float", "java.lang.Float" -> Float.isInfinite(decimal.floatValue());
            case "double", "java.lang.Double" -> Double.isInfinite(decimal.doubleValue());
            default -> false;
        };
        if (infinite) {
            throw new IllegalArgumentException("out of the range of a " + javaType.getName());
        }
        // GraphQL Java reads it as a double, whatever the Java type
        if (scalar.equals(ScalarTypes.FLOAT) && Double.isInfinite(decimal.doubleValue())) {
            throw new IllegalArgumentException("out of the range of the type Float");
        }
        return decimal;
    }

    private static boolean isInLimits(BigDecimal decimal) {
        return decimal.precision() <= MAX_DIGITS && Math.abs((long) decimal.scale()) <= MAX_DIGITS;
    }

    /**
     * Whether the scalar of an input field reads a number as a schema file writes it. A scalar of
     * integers reads no literal with a fraction or an exponent, even if it is an integer, and the
     * scalar of a Java type of integers can be one, whatever its name.
     *
     * @param literal  a number, or a string with one
     * @param scalar   the name of the scalar
     * @param declared the declared type of the input field
     * @return whether the scalar reads it
     */
    static boolean isRead(Value<?> literal, String scalar, ClassElement declared) {
        if (literal instanceof StringValue text) {
            return text.getValue().length() <= MAX_LENGTH && isInLimits(new BigDecimal(text.getValue()));
        }
        return !(literal instanceof FloatValue decimal) || switch (scalar) {
            case ScalarTypes.FLOAT -> true;
            case "Int", "Long", "BigInteger" -> false;
            default -> isInLimits(decimal.getValue()) && (decimal.getValue().stripTrailingZeros().scale() > 0
                    || !isIntegral(JavaTypes.resolved(JavaTypes.unwrapInput(declared))));
        };
    }

    private static Value<?> bool(String value) {
        if (value.equalsIgnoreCase("true") || value.equalsIgnoreCase("false")) {
            return new BooleanValue(Boolean.parseBoolean(value));
        }
        throw new IllegalArgumentException("not true or false");
    }

    /**
     * Reads a value of the {@code DateTime} scalar: with an offset, or without one for the
     * {@code LocalDateTime} that MicroProfile GraphQL maps to it.
     */
    private static Value<?> dateTime(String value, ClassElement javaType) {
        return switch (javaType.getName()) {
            case "java.time.LocalDateTime" -> temporal(value, LocalDateTime.class, LocalDateTime::parse);
            // read as the scalar reads it, unlike by Instant.parse, which needs the seconds
            case "java.time.Instant" -> temporal(value, Instant.class, OffsetDateTime::parse);
            // also a ZonedDateTime: the scalar does not read a region, such as [Europe/Paris]
            default -> temporal(value, OffsetDateTime.class, OffsetDateTime::parse);
        };
    }

    /**
     * @return the value as a string, once the parser of the type has read it
     */
    private static Value<?> temporal(String value, Class<?> type, Function<String, TemporalAccessor> parser) {
        try {
            parser.apply(value);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("not a " + type.getName() + ": " + e.getMessage());
        }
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
