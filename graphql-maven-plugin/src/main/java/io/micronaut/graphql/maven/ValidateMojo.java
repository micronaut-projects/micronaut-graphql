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

import io.micronaut.graphql.generator.GraphQLValidator;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Validates the SDL files of the schema and the client operations against the schema, failing with the
 * {@code file:line:column} of every problem. Bound to {@code process-classes}, so it also validates the schema
 * the annotation processor generates in code-first projects.
 *
 * @since 6.0.0
 */
@Mojo(name = "validate", defaultPhase = LifecyclePhase.PROCESS_CLASSES, threadSafe = true)
public class ValidateMojo extends AbstractGraphQLMojo {

    /**
     * The directory of the client operation documents ({@code .graphql} and {@code .gql}).
     */
    @Parameter(property = "graphql.operationsDirectory", defaultValue = "${project.basedir}/src/main/graphql")
    File operationsDirectory;

    /**
     * The report of the validation.
     */
    @Parameter(property = "graphql.validationReport", defaultValue = "${project.build.directory}/graphql/validation.txt")
    File reportFile;

    /**
     * Validates the schema and the operations.
     *
     * @throws MojoExecutionException if the report cannot be written
     * @throws MojoFailureException   if there are problems
     */
    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (skip) {
            getLog().info("Skipping the GraphQL validation");
            return;
        }
        List<Path> schema = schemaSources();
        if (!hasSchemaFiles(schema)) {
            getLog().info("No GraphQL schema files in " + schema + ", skipping the validation");
            // the report of a previous run, without clean, would show the counts and problems of the removed schema
            try {
                Files.deleteIfExists(reportFile.toPath());
            } catch (IOException e) {
                throw new MojoExecutionException("Unable to delete " + reportFile + ": " + e.getMessage(), e);
            }
            return;
        }
        GraphQLValidator.Result result = GraphQLValidator.validate(schema, List.of(operationsDirectory.toPath()), baseDirectory());
        try {
            Files.createDirectories(reportFile.toPath().toAbsolutePath().getParent());
            Files.writeString(reportFile.toPath(), result.toReport());
        } catch (IOException e) {
            throw new MojoExecutionException("Unable to write " + reportFile + ": " + e.getMessage(), e);
        }
        if (!result.isValid()) {
            result.problems().forEach(problem -> getLog().error(problem.format()));
            throw new MojoFailureException("GraphQL validation failed with " + result.problems().size() + " problem(s):"
                + System.lineSeparator() + String.join(System.lineSeparator(), result.problems().stream().map(Object::toString).toList()));
        }
        getLog().info("GraphQL validation: " + result.schemaFiles().size() + " schema file(s), "
            + result.operationFiles().size() + " operation file(s), no problem");
    }

    /**
     * @return the directory of the client operation documents
     */
    public File getOperationsDirectory() {
        return operationsDirectory;
    }

    /**
     * @return the report of the validation
     */
    public File getReportFile() {
        return reportFile;
    }
}
