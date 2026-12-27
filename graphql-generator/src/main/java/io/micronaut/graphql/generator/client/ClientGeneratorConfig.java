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
package io.micronaut.graphql.generator.client;

import graphql.Scalars;
import org.jspecify.annotations.Nullable;

import javax.lang.model.SourceVersion;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * The configuration of the client generator.
 *
 * @param schemaSources         the SDL files and directories of the schema the operations target
 * @param operationSources      the operation documents and directories
 * @param outputDirectory       the directory to write the Java sources to
 * @param packageName           the package of the generated types
 * @param serdeable             whether to annotate the generated types with
 *                              {@code @io.micronaut.serde.annotation.Serdeable}
 * @param scalars               the Java types of scalars, by scalar name or {@code Type.field}, overriding
 *                              classpath {@value #SCALARS_RESOURCE} descriptors and {@link #DEFAULT_SCALARS};
 *                              scalars without mapping are generated as {@code Object} unless
 *                              {@code failOnUnmappedScalars} is {@code true}
 * @param baseDir               the directory to show paths relative to in problems, or {@code null}
 * @param nullability           the nullability annotation mode, defaulting to {@link NullabilityMode#JSPECIFY}
 * @param failOnUnmappedScalars whether an unmapped custom scalar causes generation to fail instead of
 *                              generating {@code Object} with a warning
 * @param style                 the {@link ClientEmitter#name()} style to use, defaulting to {@value #DEFAULT_STYLE}
 * @since 6.0.0
 */
public record ClientGeneratorConfig(
    List<Path> schemaSources,
    List<Path> operationSources,
    Path outputDirectory,
    String packageName,
    boolean serdeable,
    Map<String, String> scalars,
    @Nullable Path baseDir,
    NullabilityMode nullability,
    boolean failOnUnmappedScalars,
    String style
) {

    /**
     * The Java types of the built-in scalars.
     */
    public static final Map<String, String> DEFAULT_SCALARS = Map.of(
        Scalars.GraphQLID.getName(), "String",
        Scalars.GraphQLInt.getName(), "Integer",
        Scalars.GraphQLFloat.getName(), "Double",
        Scalars.GraphQLBoolean.getName(), "Boolean",
        Scalars.GraphQLString.getName(), "String"
    );

    /**
     * The package used when none is configured.
     */
    public static final String DEFAULT_PACKAGE = "graphql.client";

    /**
     * The default {@link ClientEmitter} style backed by Micronaut SourceGen.
     */
    public static final String DEFAULT_STYLE = "records";

    /**
     * Classpath resource providing scalar mappings in {@code fully.qualified.Type=ScalarName} format,
     * matching the compile-time descriptor contract in {@code graphql-processor}.
     */
    public static final String SCALARS_RESOURCE = "META-INF/micronaut/graphql/scalars.properties";

    /**
     * Canonical compact constructor.
     */
    public ClientGeneratorConfig {
        schemaSources = List.copyOf(schemaSources);
        operationSources = List.copyOf(operationSources);
        Objects.requireNonNull(outputDirectory, "outputDirectory");
        if (packageName == null || packageName.isBlank()) {
            packageName = DEFAULT_PACKAGE;
        }
        packageName = packageName.strip();
        // each segment an identifier that is not a keyword, true, false, null or _, which javac rejects
        if (!SourceVersion.isName(packageName)) {
            throw new IllegalArgumentException("Invalid package name for the generated GraphQL client: " + packageName);
        }
        scalars = Map.copyOf(new LinkedHashMap<>(scalars));
        scalars.forEach((key, value) -> {
            if (value != null && !value.isBlank()) {
                validateJavaType(key, value.strip());
            }
        });
        nullability = nullability == null ? NullabilityMode.JSPECIFY : nullability;
        style = (style == null || style.isBlank()) ? DEFAULT_STYLE : style.strip();
    }

    /**
     * Validates a configured scalar Java type name (supporting parameterized and array types) to
     * prevent code injection into generated sources.
     */
    private static void validateJavaType(String key, String type) {
        if (type.indexOf('\n') >= 0 || type.indexOf('\r') >= 0 || type.indexOf(';') >= 0) {
            throw new IllegalArgumentException("Invalid Java type for GraphQL scalar '" + key + "': " + type);
        }
        String stripped = type.replace("[]", "").strip();
        int angle = stripped.indexOf('<');
        String raw = angle < 0 ? stripped : stripped.substring(0, angle).strip();
        if (!SourceVersion.isName(raw) && !isPrimitiveType(raw)) {
            throw new IllegalArgumentException("Invalid Java type for GraphQL scalar '" + key + "': " + type);
        }
        if (angle >= 0) {
            if (!stripped.endsWith(">")) {
                throw new IllegalArgumentException("Invalid Java type for GraphQL scalar '" + key + "': " + type);
            }
            String inner = stripped.substring(angle + 1, stripped.length() - 1).strip();
            if (inner.isEmpty()) {
                throw new IllegalArgumentException("Invalid Java type for GraphQL scalar '" + key + "': " + type);
            }
            int depth = 0;
            int start = 0;
            for (int i = 0; i < inner.length(); i++) {
                char c = inner.charAt(i);
                if (c == '<') {
                    depth++;
                } else if (c == '>') {
                    depth--;
                    if (depth < 0) {
                        throw new IllegalArgumentException("Invalid Java type for GraphQL scalar '" + key + "': " + type);
                    }
                } else if (c == ',' && depth == 0) {
                    validateJavaType(key, inner.substring(start, i).strip());
                    start = i + 1;
                }
            }
            if (depth != 0) {
                throw new IllegalArgumentException("Invalid Java type for GraphQL scalar '" + key + "': " + type);
            }
            validateJavaType(key, inner.substring(start).strip());
        }
    }

    private static boolean isPrimitiveType(String name) {
        return switch (name) {
            case "boolean", "byte", "short", "char", "int", "long", "float", "double" -> true;
            default -> false;
        };
    }

    /**
     * Convenience constructor using default {@link NullabilityMode#JSPECIFY}, warning on unmapped scalars,
     * and the {@value #DEFAULT_STYLE} emitter style.
     *
     * @param schemaSources    the SDL files and directories of the schema the operations target
     * @param operationSources the operation documents and directories
     * @param outputDirectory  the directory to write the Java sources to
     * @param packageName      the package of the generated types
     * @param serdeable        whether to annotate the generated types with {@code @Serdeable}
     * @param scalars          the Java types of scalars, by scalar name or {@code Type.field}
     * @param baseDir          the directory to show paths relative to in problems, or {@code null}
     */
    public ClientGeneratorConfig(
        List<Path> schemaSources,
        List<Path> operationSources,
        Path outputDirectory,
        String packageName,
        boolean serdeable,
        Map<String, String> scalars,
        @Nullable Path baseDir
    ) {
        this(schemaSources, operationSources, outputDirectory, packageName, serdeable, scalars, baseDir,
            NullabilityMode.JSPECIFY, false, DEFAULT_STYLE);
    }

    /**
     * Resolves the Java type of a scalar without field context.
     *
     * @param scalar the name of a scalar
     * @return the Java type of the scalar, or {@code null} if it has none
     */
    public @Nullable String javaTypeOfScalar(String scalar) {
        return javaTypeOfScalar(scalar, Map.of());
    }

    /**
     * Resolves the Java type of a scalar using explicit configuration, classpath descriptors, and built-in defaults.
     *
     * @param scalar           the name of a scalar
     * @param classpathScalars mappings discovered from {@value #SCALARS_RESOURCE} ({@code ScalarName -> JavaType})
     * @return the Java type of the scalar, or {@code null} if it has none
     */
    public @Nullable String javaTypeOfScalar(String scalar, Map<String, String> classpathScalars) {
        String configured = scalars.get(scalar);
        if (configured != null && !configured.isBlank()) {
            return configured.strip();
        }
        String discovered = classpathScalars.get(scalar);
        if (discovered != null && !discovered.isBlank()) {
            return discovered.strip();
        }
        return DEFAULT_SCALARS.get(scalar);
    }

    /**
     * Resolves the Java type of a field's scalar, checking {@code Type.field} overrides before scalar-level mappings.
     *
     * @param typeName  the enclosing GraphQL type name
     * @param fieldName the GraphQL field name
     * @param scalar    the scalar name
     * @return the Java type of the scalar, or {@code null} if it has none
     */
    public @Nullable String javaTypeOfFieldScalar(String typeName, String fieldName, String scalar) {
        return javaTypeOfFieldScalar(typeName, fieldName, scalar, Map.of());
    }

    /**
     * Resolves the Java type of a field's scalar, checking {@code Type.field} overrides, scalar-level
     * configuration, classpath {@value #SCALARS_RESOURCE} descriptors, and {@link #DEFAULT_SCALARS}.
     *
     * @param typeName         the enclosing GraphQL type name
     * @param fieldName        the GraphQL field name
     * @param scalar           the scalar name
     * @param classpathScalars mappings discovered from {@value #SCALARS_RESOURCE} ({@code ScalarName -> JavaType})
     * @return the Java type of the scalar, or {@code null} if it has none
     */
    public @Nullable String javaTypeOfFieldScalar(String typeName, String fieldName, String scalar,
                                                  Map<String, String> classpathScalars) {
        String fieldOverride = scalars.get(typeName + "." + fieldName);
        if (fieldOverride != null && !fieldOverride.isBlank()) {
            return fieldOverride.strip();
        }
        return javaTypeOfScalar(scalar, classpathScalars);
    }

    /**
     * Loads scalar mappings from {@value #SCALARS_RESOURCE} resources visible to the given class loader.
     *
     * <p>Resource entries follow the {@code fully.qualified.Type=ScalarName} format shared with
     * {@code graphql-processor} and are inverted to {@code ScalarName -> JavaType}. Resources are read in
     * deterministic URL order; if multiple Java types map to the same scalar name, the first mapping wins.</p>
     *
     * @param classLoader the class loader to scan, or {@code null} for none
     * @return an immutable map of {@code ScalarName -> JavaType}
     */
    public static Map<String, String> loadClasspathScalars(@Nullable ClassLoader classLoader) {
        if (classLoader == null) {
            return Map.of();
        }
        Map<String, String> scalars = new LinkedHashMap<>();
        scalarResources(classLoader).forEach((location, url) -> readScalars(location, url, scalars));
        return scalars.isEmpty() ? Map.of() : Map.copyOf(scalars);
    }

    private static Map<String, URL> scalarResources(ClassLoader classLoader) {
        Map<String, URL> urls = new TreeMap<>();
        try {
            Enumeration<URL> resources = classLoader.getResources(SCALARS_RESOURCE);
            while (resources.hasMoreElements()) {
                URL url = resources.nextElement();
                urls.putIfAbsent(url.toExternalForm(), url);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to scan classpath for " + SCALARS_RESOURCE + ": " + e.getMessage(), e);
        }
        return urls;
    }

    private static void readScalars(String location, URL url, Map<String, String> scalars) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(url.openStream(), StandardCharsets.UTF_8))) {
            String line;
            int lineNumber = 0;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                String entry = line.strip();
                if (!entry.isEmpty() && !entry.startsWith("#") && !entry.startsWith("!")) {
                    readScalar(entry, location, lineNumber, scalars);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to read " + location + ": " + e.getMessage(), e);
        }
    }

    private static void readScalar(String entry, String location, int lineNumber, Map<String, String> scalars) {
        int equals = entry.indexOf('=');
        String javaType = equals < 0 ? "" : entry.substring(0, equals).strip();
        String scalarName = entry.substring(equals + 1).strip();
        if (javaType.isEmpty() || scalarName.isEmpty()) {
            throw new IllegalArgumentException("Invalid entry in " + location + " at line " + lineNumber
                + ": '" + entry + "'. Expected fully.qualified.Type=ScalarName");
        }
        scalars.putIfAbsent(scalarName, javaType);
    }
}
