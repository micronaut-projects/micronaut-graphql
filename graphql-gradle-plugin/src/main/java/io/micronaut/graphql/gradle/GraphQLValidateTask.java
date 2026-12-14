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
package io.micronaut.graphql.gradle;

import io.micronaut.graphql.generator.GraphQLValidator;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.FileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.CacheableTask;
import org.gradle.api.tasks.IgnoreEmptyDirectories;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.SkipWhenEmpty;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Validates the SDL files of the schema and the client operations against the schema, failing with the
 * {@code file:line:column} of every problem.
 *
 * @since 6.0.0
 */
@CacheableTask
public abstract class GraphQLValidateTask extends AbstractGraphQLTask {

    /**
     * @return the SDL files of the schema; the task is skipped when there are none
     */
    @Override
    @InputFiles
    @SkipWhenEmpty
    @PathSensitive(PathSensitivity.RELATIVE)
    @IgnoreEmptyDirectories
    public abstract ConfigurableFileCollection getSchemaFiles();

    /**
     * @return the client operation documents to validate against the schema
     */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    @IgnoreEmptyDirectories
    public abstract ConfigurableFileCollection getOperationFiles();

    /**
     * @return the report of the validation
     */
    @OutputFile
    public abstract RegularFileProperty getReportFile();

    /**
     * Validates the schema and the operations.
     */
    @TaskAction
    public void validate() {
        FileCollection operations = getOperationFiles();
        GraphQLValidator.Result result = GraphQLValidator.validate(paths(getSchemaFiles()), paths(operations), baseDirectory());
        Path report = getReportFile().get().getAsFile().toPath();
        try {
            Files.createDirectories(report.getParent());
            Files.writeString(report, result.toReport());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (!result.isValid()) {
            StringBuilder message = new StringBuilder("GraphQL validation failed with ")
                .append(result.problems().size()).append(" problem(s):");
            result.problems().forEach(problem -> message.append(System.lineSeparator()).append(problem.format()));
            throw new GradleException(message.toString());
        }
        getLogger().info("GraphQL validation: {} schema file(s), {} operation file(s), no problem",
            result.schemaFiles().size(), result.operationFiles().size());
    }
}
