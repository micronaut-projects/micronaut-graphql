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

import org.jspecify.annotations.Nullable;

import javax.lang.model.SourceVersion;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The configuration of the client generator.
 *
 * @param schemaSources    the SDL files and directories of the schema the operations target
 * @param operationSources the operation documents and directories
 * @param outputDirectory  the directory to write the Java sources to
 * @param packageName      the package of the generated types
 * @param serdeable        whether to annotate the generated types with
 *                         {@code @io.micronaut.serde.annotation.Serdeable}
 * @param scalars          the Java types of scalars, by scalar name, overriding {@link #DEFAULT_SCALARS};
 *                         scalars without mapping are generated as {@code Object}
 * @param baseDir          the directory to show paths relative to in problems, or {@code null}
 * @since 6.0.0
 */
public record ClientGeneratorConfig(
    List<Path> schemaSources,
    List<Path> operationSources,
    Path outputDirectory,
    String packageName,
    boolean serdeable,
    Map<String, String> scalars,
    @Nullable Path baseDir
) {

    /**
     * The Java types of the built-in scalars.
     */
    public static final Map<String, String> DEFAULT_SCALARS = Map.of(
        "ID", "String",
        "Int", "Integer",
        "Float", "Double",
        "Boolean", "Boolean",
        "String", "String"
    );

    /**
     * The package used when none is configured.
     */
    public static final String DEFAULT_PACKAGE = "graphql.client";

    /**
     * @param schemaSources    the SDL files and directories of the schema the operations target
     * @param operationSources the operation documents and directories
     * @param outputDirectory  the directory to write the Java sources to
     * @param packageName      the package of the generated types
     * @param serdeable        whether to annotate the generated types with {@code @Serdeable}
     * @param scalars          the Java types of scalars, by scalar name
     * @param baseDir          the directory to show paths relative to in problems, or {@code null}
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
    }

    /**
     * @param scalar the name of a scalar
     * @return the Java type of the scalar, or {@code null} if it has none
     */
    public @Nullable String javaTypeOfScalar(String scalar) {
        String configured = scalars.get(scalar);
        if (configured != null && !configured.isBlank()) {
            return configured.strip();
        }
        return DEFAULT_SCALARS.get(scalar);
    }
}
