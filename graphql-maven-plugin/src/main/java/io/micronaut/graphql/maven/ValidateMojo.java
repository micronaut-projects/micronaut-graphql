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
import org.apache.maven.plugin.MojoExecution;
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
import java.util.Set;

/**
 * Validates the SDL files of the schema and the client operations against the client schema, or the schema when
 * no {@code clientSchemaFiles} are configured, failing with the {@code file:line:column} of every problem. Bound to {@code process-classes}, so it also validates the schema
 * the annotation processor generates in code-first projects.
 *
 * @since 6.0.0
 */
@Mojo(name = "validate", defaultPhase = LifecyclePhase.PROCESS_CLASSES, threadSafe = true)
public class ValidateMojo extends AbstractGraphQLMojo {

    private static final Set<String> MAVEN_EXECUTION_IDS = Set.of("default", "default-cli", "default-validate");

    /**
     * SDL files or directories of the schema of the API the client operations call, when it is not the schema of
     * the application ({@code schemaFiles} or {@code schemaDirectory}).
     */
    @Parameter
    List<File> clientSchemaFiles = List.of();

    /**
     * The directory of the client operation documents ({@code .graphql} and {@code .gql}).
     */
    @Parameter(property = "graphql.operationsDirectory", defaultValue = "${project.basedir}/src/main/graphql")
    File operationsDirectory;

    /**
     * The report of the validation: by default {@code ${project.build.directory}/graphql/validation.txt} for the
     * execution ids Maven gives the goal, {@code default}, {@code default-cli} and {@code default-validate}, which
     * share it, and {@code validation-<execution id>-<digest>.txt} in the same directory for any other id, so that
     * executions do not replace or delete the report of another.
     */
    @Parameter(property = "graphql.validationReport")
    File reportFile;

    /**
     * The execution, whose id names the default report of a named execution.
     */
    @Parameter(defaultValue = "${mojoExecution}", readonly = true)
    MojoExecution mojoExecution;

    /**
     * Validates the schema and the operations.
     *
     * @throws MojoExecutionException if the report cannot be written
     * @throws MojoFailureException   if there are problems
     */
    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        File report = getReportFile();
        if (skip) {
            getLog().info("Skipping the GraphQL validation");
            return;
        }
        List<Path> schema = schemaSources();
        List<Path> clientSchema = paths(clientSchemaFiles);
        if (clientSchema.isEmpty() && !hasSchemaFiles(schema)) {
            if (codeFirst && (schemaFiles == null || schemaFiles.isEmpty())) {
                // the schema was asked for, so its absence may be a mistyped module id, or a compilation without the processor
                getLog().warn("No generated GraphQL schema matches " + getGeneratedSchemaPath() + " in "
                    + project.getBuild().getOutputDirectory() + ", skipping the validation");
            } else {
                getLog().info("No GraphQL schema files in " + schema + ", skipping the validation");
            }
            // the report of a previous run, without clean, would show the counts and problems of the removed schema
            try {
                Files.deleteIfExists(report.toPath());
            } catch (IOException e) {
                throw new MojoExecutionException("Unable to delete " + report + ": " + e.getMessage(), e);
            }
            return;
        }
        GraphQLValidator.Result result = GraphQLValidator.validate(schema, clientSchema, List.of(operationsDirectory.toPath()), baseDirectory());
        try {
            Files.createDirectories(report.toPath().toAbsolutePath().getParent());
            Files.writeString(report.toPath(), result.toReport());
        } catch (IOException e) {
            throw new MojoExecutionException("Unable to write " + report + ": " + e.getMessage(), e);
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
     * @return the SDL files of the schema the client operations are written for, empty for the schema of the
     * application
     */
    public List<File> getClientSchemaFiles() {
        return clientSchemaFiles;
    }

    /**
     * @return the directory of the client operation documents
     */
    public File getOperationsDirectory() {
        return operationsDirectory;
    }

    /**
     * @return the report of the validation, the configured one or the default one of the execution
     */
    public File getReportFile() {
        if (reportFile != null) {
            return reportFile;
        }
        String id = mojoExecution == null ? null : mojoExecution.getExecutionId();
        // the ids Maven gives the goal have the documented report: the execution without an id, of the command line
        // and of a packaging; a configured id that only starts like them is named
        boolean named = id != null && !id.isBlank() && !MAVEN_EXECUTION_IDS.contains(id);
        return new File(project.getBuild().getDirectory(), "graphql/"
            + (named ? "validation-" + executionName(id) + ".txt" : "validation.txt"));
    }
}
