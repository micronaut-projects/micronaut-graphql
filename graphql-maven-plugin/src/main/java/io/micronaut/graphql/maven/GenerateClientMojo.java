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
package io.micronaut.graphql.maven;

import io.micronaut.graphql.generator.GraphQLSourceException;
import io.micronaut.graphql.generator.SourceFiles;
import io.micronaut.graphql.generator.client.ClientGenerator;
import io.micronaut.graphql.generator.client.ClientGeneratorConfig;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Generates Java records for the client operations and adds them to the compile source roots: a record per
 * operation with nested records for its selections, plus the enums and input objects the operations use. It
 * reads the schema of {@code schemaDirectory} (or {@code schemaFiles}) even in code-first projects, because
 * it runs before the compilation.
 *
 * @since 6.0.0
 */
@Mojo(name = "generate-client", defaultPhase = LifecyclePhase.GENERATE_SOURCES, threadSafe = true)
public class GenerateClientMojo extends AbstractGraphQLMojo {

    /**
     * The directory of the client operation documents ({@code .graphql} and {@code .gql}).
     */
    @Parameter(property = "graphql.operationsDirectory", defaultValue = "${project.basedir}/src/main/graphql")
    File operationsDirectory;

    /**
     * The package of the generated types.
     */
    @Parameter(property = "graphql.packageName", defaultValue = ClientGeneratorConfig.DEFAULT_PACKAGE)
    String packageName = ClientGeneratorConfig.DEFAULT_PACKAGE;

    /**
     * Whether to annotate the generated types with {@code @Serdeable}; the project then needs
     * {@code micronaut-serde-api}.
     */
    @Parameter(property = "graphql.serdeable", defaultValue = "false")
    boolean serdeable;

    /**
     * The Java types of scalars by scalar name, overriding the defaults of the built-in scalars; scalars without
     * mapping are generated as {@code Object}.
     */
    @Parameter
    Map<String, String> scalars = Map.of();

    /**
     * The directory of the generated sources.
     */
    @Parameter(property = "graphql.outputDirectory", defaultValue = "${project.build.directory}/generated-sources/graphql")
    File outputDirectory;

    /**
     * Generates the sources.
     *
     * @throws MojoFailureException if the schema or the operations are invalid
     */
    @Override
    public void execute() throws MojoFailureException {
        if (skip) {
            getLog().info("Skipping the GraphQL client generation");
            return;
        }
        if (SourceFiles.expand(List.of(operationsDirectory.toPath()), SourceFiles.OPERATION_EXTENSIONS).isEmpty()) {
            // the operations were removed: the sources generated from them must not be compiled
            List<Path> deleted = ClientGenerator.clean(outputDirectory.toPath());
            getLog().info("No GraphQL operations in " + operationsDirectory + ", skipping the client generation"
                + (deleted.isEmpty() ? "" : " and deleting the " + deleted.size() + " source file(s) generated before"));
            return;
        }
        List<Path> schema = schemaFiles != null && !schemaFiles.isEmpty()
            ? schemaFiles.stream().map(File::toPath).toList()
            : List.of(schemaDirectory.toPath());
        ClientGenerator.Result result;
        try {
            result = ClientGenerator.generate(new ClientGeneratorConfig(schema, List.of(operationsDirectory.toPath()),
                outputDirectory.toPath(), packageName, serdeable, scalars == null ? Map.of() : scalars, baseDirectory()));
        } catch (GraphQLSourceException e) {
            throw new MojoFailureException(e.getMessage(), e);
        }
        result.warnings().forEach(warning -> getLog().warn(warning));
        project.addCompileSourceRoot(outputDirectory.getAbsolutePath());
        getLog().info("Generated " + result.files().size() + " GraphQL client source file(s) in " + outputDirectory);
    }

    /**
     * @return the directory of the client operation documents
     */
    public File getOperationsDirectory() {
        return operationsDirectory;
    }

    /**
     * @return the package of the generated types
     */
    public String getPackageName() {
        return packageName;
    }

    /**
     * @return whether the generated types are annotated with {@code @Serdeable}
     */
    public boolean isSerdeable() {
        return serdeable;
    }

    /**
     * @return the Java types of scalars by scalar name
     */
    public Map<String, String> getScalars() {
        return scalars;
    }

    /**
     * @return the directory of the generated sources
     */
    public File getOutputDirectory() {
        return outputDirectory;
    }
}
