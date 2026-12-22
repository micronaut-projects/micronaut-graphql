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

import io.micronaut.graphql.annotation.GraphQLId;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import org.jspecify.annotations.Nullable;

import java.util.Set;

/**
 * Tells whether the values of a Java type can be those of a scalar of the schema.
 *
 * @since 6.0.0
 */
final class ScalarChecks {

    private static final Set<String> INTEGRAL = Set.of(
            "int", "long", "short", "byte",
            "java.lang.Integer", "java.lang.Long", "java.lang.Short", "java.lang.Byte",
            "java.math.BigInteger", JavaTypes.OPTIONAL_INT, JavaTypes.OPTIONAL_LONG);
    private static final Set<String> FLOATING = Set.of(
            "float", "double", "java.lang.Float", "java.lang.Double", "java.math.BigDecimal", "java.lang.Number",
            JavaTypes.OPTIONAL_DOUBLE);
    private static final Set<String> BOOLEAN = Set.of("boolean", "java.lang.Boolean");

    /**
     * The types of the JDK, besides those that a generated schema maps to a scalar, whose
     * {@code toString()} gives a text that Micronaut converts back to an equal value.
     */
    private static final Set<String> TEXT = Set.of(
            "java.io.File", "java.net.URI", "java.net.URL", "java.nio.charset.Charset", "java.nio.file.Path",
            "java.time.Duration", "java.time.MonthDay", "java.time.OffsetTime", "java.time.Period", "java.time.Year",
            "java.time.YearMonth", "java.time.ZoneId", "java.time.ZoneOffset", "java.util.Currency", "java.util.Locale");

    /**
     * The numbers and the dates and times among the scalars that the module provides. An
     * application can replace their coercers, so a type that no scalar is known for binds to them.
     */
    private static final Set<String> NUMBERS = Set.of("Long", "BigInteger", "BigDecimal");
    private static final Set<String> TEMPORALS = Set.of("Date", "Time", "LocalDateTime", "DateTime");

    private final ScalarTypes scalars;

    /**
     * @param scalars the scalars that annotations and build options map Java types to
     */
    ScalarChecks(ScalarTypes scalars) {
        this.scalars = scalars;
    }

    /**
     * @param scalar the name of a scalar of the schema
     * @param type   a Java type
     * @param at     the element that uses the type, which can name a scalar for it
     * @return whether the values of the type can be those of the scalar
     */
    boolean accepts(String scalar, ClassElement type, Element at) {
        return accepts(scalar, type) || switch (scalar) {
            case ScalarTypes.INT, ScalarTypes.FLOAT, ScalarTypes.BOOLEAN -> false;
            case ScalarTypes.ID -> isMapped(type, at) || at.hasAnnotation(GraphQLId.class)
                    || type.getTypeAnnotationMetadata().hasAnnotation(GraphQLId.class);
            default -> isMapped(type, at);
        };
    }

    /**
     * @return whether an annotation or a build option maps the type to a scalar, whichever it is:
     * the mapping says that the type has one value, which a coercer or a type converter knows
     */
    private boolean isMapped(ClassElement type, Element at) {
        return scalars.customScalarName(at, type) != null || scalars.customScalarName(null, JavaTypes.resolved(type)) != null;
    }

    /**
     * @param scalar the name of a scalar of the schema
     * @param type   a Java type that no annotation or build option maps to a scalar
     * @return whether the values of the type can be those of the scalar
     */
    static boolean accepts(String scalar, ClassElement type) {
        String name = type.getName();
        return switch (scalar) {
            case ScalarTypes.INT -> INTEGRAL.contains(name);
            case ScalarTypes.FLOAT -> INTEGRAL.contains(name) || FLOATING.contains(name);
            case ScalarTypes.BOOLEAN -> BOOLEAN.contains(name);
            case ScalarTypes.STRING, ScalarTypes.ID -> isText(type);
            // a scalar that a coercer reads and writes as a list
            default -> JavaTypes.isCollection(type) || isOfKind(scalar, ScalarTypes.scalarName(type));
        };
    }

    /**
     * @return whether the text of a value of the type stands for the value: GraphQL Java takes the
     * {@code toString()} of any object for a {@code String} or an {@code ID}
     */
    private static boolean isText(ClassElement type) {
        String name = type.getName();
        if (BOOLEAN.contains(name) || name.equals(ScalarTypes.FILE_UPLOAD)) {
            return false;
        }
        return JavaTypes.resolved(type).isEnum() || TEXT.contains(name) || ScalarTypes.scalarName(type) != null;
    }

    /**
     * @param scalar a scalar that the SDL declares
     * @param known  the scalar that a generated schema maps the Java type to, if any
     */
    private static boolean isOfKind(String scalar, @Nullable String known) {
        if (known == null || known.equals(ScalarTypes.STRING)) {
            return true;
        }
        if (NUMBERS.contains(scalar)) {
            return NUMBERS.contains(known) || known.equals(ScalarTypes.INT) || known.equals(ScalarTypes.FLOAT);
        }
        return !TEMPORALS.contains(scalar) || TEMPORALS.contains(known);
    }
}
