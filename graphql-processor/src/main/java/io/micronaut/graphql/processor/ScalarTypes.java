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

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.graphql.annotation.GraphQLScalar;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static java.util.Map.entry;

/**
 * The GraphQL scalars that Java types map to in the schema that {@link SchemaGenerator} generates:
 * those of the well-known types, and those that {@link GraphQLScalar} and the build options give.
 *
 * @since 6.0.0
 */
final class ScalarTypes {

    static final String STRING = "String";
    static final String BOOLEAN = "Boolean";
    static final String ID = "ID";
    static final String INT = "Int";
    static final String FLOAT = "Float";
    /**
     * The scalar of a file of a multipart request, {@code GraphQLUploadScalar}.
     */
    static final String UPLOAD = "Upload";
    /**
     * The class of the values of {@link #UPLOAD}, known by name: only a module that uses it needs
     * Micronaut HTTP on its classpath.
     */
    static final String FILE_UPLOAD = "io.micronaut.http.multipart.CompletedFileUpload";

    private static final String LONG = "Long";
    private static final String DATE_TIME = "DateTime";

    private static final Map<String, String> SCALARS = Map.ofEntries(
            entry("java.lang.String", STRING),
            entry("java.lang.CharSequence", STRING),
            entry("char", STRING),
            entry("java.lang.Character", STRING),
            entry("int", INT),
            entry("java.lang.Integer", INT),
            entry("short", INT),
            entry("java.lang.Short", INT),
            entry("byte", INT),
            entry("java.lang.Byte", INT),
            entry("float", FLOAT),
            entry("java.lang.Float", FLOAT),
            entry("double", FLOAT),
            entry("java.lang.Double", FLOAT),
            entry("boolean", BOOLEAN),
            entry("java.lang.Boolean", BOOLEAN),
            entry("java.util.UUID", ID),
            entry("long", LONG),
            entry("java.lang.Long", LONG),
            entry("java.math.BigInteger", "BigInteger"),
            entry("java.math.BigDecimal", "BigDecimal"),
            entry("java.time.LocalDate", "Date"),
            entry("java.time.LocalTime", "Time"),
            entry("java.time.OffsetTime", "Time"),
            entry("java.time.LocalDateTime", "LocalDateTime"),
            entry("java.time.OffsetDateTime", DATE_TIME),
            entry("java.time.ZonedDateTime", DATE_TIME),
            entry("java.time.Instant", DATE_TIME),
            entry(FILE_UPLOAD, UPLOAD),
            entry(JavaTypes.OPTIONAL_INT, INT),
            entry(JavaTypes.OPTIONAL_LONG, LONG),
            entry(JavaTypes.OPTIONAL_DOUBLE, FLOAT));

    private static final Set<String> BUILT_IN_SCALARS = Set.of(STRING, INT, FLOAT, BOOLEAN, ID);

    private final VisitorContext context;
    private final Map<String, String> configuredScalars;

    /**
     * The conflicts that are not reported yet, by Java type.
     */
    private final Map<String, String> conflicts;
    private final Element fallback;

    /**
     * @param context           the visitor context
     * @param configuredScalars custom scalar mappings from build options
     * @param conflicts         the Java types whose mappings conflict, with the error
     * @param fallback          the element on which to report a conflict of a use without one
     */
    ScalarTypes(VisitorContext context, Map<String, String> configuredScalars, Map<String, String> conflicts, Element fallback) {
        this.context = context;
        this.configuredScalars = configuredScalars;
        this.conflicts = new HashMap<>(conflicts);
        this.fallback = fallback;
    }

    /**
     * @param type a type
     * @return the scalar of a well-known type such as {@code String} or {@code Instant}, or
     * {@code null} when the type is not one
     */
    static @Nullable String scalarName(ClassElement type) {
        return SCALARS.get(type.getName());
    }

    /**
     * @param scalar the name of a scalar
     * @return whether every schema has the scalar, without a definition
     */
    static boolean isBuiltIn(String scalar) {
        return BUILT_IN_SCALARS.contains(scalar);
    }

    /**
     * @param at   the element that uses the type, if it can name a scalar for it
     * @param type a type
     * @param id   whether the value is an {@code ID}, which a scalar that the build options map its
     *             type to does not replace: a {@code long} with {@code @GraphQLId} is an {@code ID}
     *             whatever scalar {@code long} is mapped to
     * @return the scalar that an annotation, or else the build options, map the type to, or
     * {@code null} for none
     */
    @Nullable String customScalarName(@Nullable Element at, ClassElement type, boolean id) {
        if (at != null && at.hasAnnotation(GraphQLScalar.class)) {
            return annotatedName(at, type);
        }
        if (JavaTypes.typeAnnotationMetadata(type).hasAnnotation(GraphQLScalar.class)) {
            return annotatedName(JavaTypes.typeAnnotationMetadata(type), type);
        }
        // the wildcard ? super Point has the name and the annotations of Point, but not only its values
        ClassElement mapped = JavaTypes.withoutWildcard(type);
        if (mapped.hasAnnotation(GraphQLScalar.class)) {
            return annotatedName(mapped, mapped);
        }
        return id ? null : configured(mapped.getName(), at);
    }

    /**
     * @return the scalar that the build options or the descriptors map the type to, after failing
     * the build, once for each type, if the descriptors disagree on it
     */
    private @Nullable String configured(String javaType, @Nullable Element at) {
        String conflict = conflicts.remove(javaType);
        if (conflict != null) {
            context.fail(conflict, at != null ? at : fallback);
        }
        return configuredScalars.get(javaType);
    }

    /**
     * The scalar that a collection class maps to as a whole, through the annotation on its
     * declaration or the configured scalars, rather than through its elements: a class such as
     * {@code Coordinates implements Iterable<Double>} mapped to {@code Point} is one value. A
     * {@code @GraphQLScalar} on a use of a collection, as in {@code @GraphQLScalar("Url") List<String>},
     * still maps its elements.
     *
     * @param type a type
     * @return the scalar, or {@code null} when the type is not a collection mapped to one
     */
    @Nullable String collectionScalarName(ClassElement type) {
        if (type.isArray() || !(JavaTypes.isCollection(type) || JavaTypes.isMulti(type))) {
            return null;
        }
        String configured = configured(type.getName(), null);
        if (configured != null) {
            return configured;
        }
        ClassElement declaration = context.getClassElement(type.getName()).orElse(null);
        if (declaration == null || !declaration.hasDeclaredAnnotation(GraphQLScalar.class)) {
            return null;
        }
        return annotatedName(declaration, declaration);
    }

    /**
     * @param annotations the annotations with {@code @GraphQLScalar}
     * @param type        the type that they map to the scalar
     * @return the name that {@code @GraphQLScalar} gives the scalar, or else the simple name of the type
     */
    private static String annotatedName(AnnotationMetadata annotations, ClassElement type) {
        return annotations.stringValue(GraphQLScalar.class).filter(s -> !s.isBlank()).orElseGet(() -> JavaTypes.simpleName(type));
    }
}
