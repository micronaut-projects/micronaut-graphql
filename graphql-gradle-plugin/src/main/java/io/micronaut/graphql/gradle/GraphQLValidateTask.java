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

import io.micronaut.graphql.gradle.worker.ValidateAction;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.CacheableTask;
import org.gradle.api.tasks.IgnoreEmptyDirectories;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.SkipWhenEmpty;
import org.gradle.api.tasks.TaskAction;

import java.util.List;

/**
 * Validates the SDL files of the schema, and the client operations against the client schema (or the schema
 * when the client schema has no file), failing with the {@code file:line:column} of every problem. The task is
 * skipped when neither schema has a file.
 *
 * @since 6.0.0
 */
@CacheableTask
public abstract class GraphQLValidateTask extends AbstractGraphQLTask {

    /**
     * @return the SDL files of the schema
     */
    @Override
    @InputFiles
    @SkipWhenEmpty
    @PathSensitive(PathSensitivity.RELATIVE)
    @IgnoreEmptyDirectories
    public abstract ConfigurableFileCollection getSchemaFiles();

    /**
     * @return the SDL files of the schema the client operations target, by default {@code client.schemaFiles}
     * of the {@code graphql} extension
     */
    @InputFiles
    @SkipWhenEmpty
    @PathSensitive(PathSensitivity.RELATIVE)
    @IgnoreEmptyDirectories
    public abstract ConfigurableFileCollection getClientSchemaFiles();

    /**
     * @return the paths of {@link #getClientSchemaFiles()} that are not files, for the reason that
     * {@link #getSchemaPathsOtherThanFiles()} gives
     */
    @Input
    public Provider<List<String>> getClientSchemaPathsOtherThanFiles() {
        return pathsOtherThanFiles(getClientSchemaFiles(), getBaseDirectory());
    }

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
        workQueue().submit(ValidateAction.class, parameters -> {
            parameters.getSchemaFiles().from(getSchemaFiles());
            parameters.getClientSchemaFiles().from(getClientSchemaFiles());
            parameters.getOperationFiles().from(getOperationFiles());
            parameters.getBaseDirectory().set(getBaseDirectory());
            parameters.getReportFile().set(getReportFile());
        });
    }
}
