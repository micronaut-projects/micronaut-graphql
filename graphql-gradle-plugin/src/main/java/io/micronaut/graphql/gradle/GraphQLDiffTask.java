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

import io.micronaut.graphql.gradle.worker.DiffAction;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.CacheableTask;
import org.gradle.api.tasks.IgnoreEmptyDirectories;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.SkipWhenEmpty;
import org.gradle.api.tasks.TaskAction;


/**
 * Compares the schema with the baseline and fails on breaking changes, writing a text and a JSON report.
 * The task is skipped while there is no baseline.
 *
 * @since 6.0.0
 */
@CacheableTask
public abstract class GraphQLDiffTask extends AbstractGraphQLTask {

    /**
     * Creates the task.
     */
    public GraphQLDiffTask() {
        onlyIf("the schema baseline exists", task -> ((GraphQLDiffTask) task).getBaselineFile().get().getAsFile().isFile());
    }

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
     * @return the schema baseline (a file that may not exist yet)
     */
    @InputFiles
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getBaselineFile();

    /**
     * @return whether the task passes despite breaking changes
     */
    @Input
    public abstract Property<Boolean> getAllowBreakingChanges();

    /**
     * @return the directory of the {@code schema-diff.txt} and {@code schema-diff.json} reports
     */
    @OutputDirectory
    public abstract DirectoryProperty getReportDirectory();

    /**
     * Compares the schema with the baseline.
     */
    @TaskAction
    public void diff() {
        workQueue().submit(DiffAction.class, parameters -> {
            parameters.getSchemaFiles().from(getSchemaFiles());
            parameters.getBaselineFile().set(getBaselineFile());
            parameters.getAllowBreakingChanges().set(getAllowBreakingChanges());
            parameters.getReportDirectory().set(getReportDirectory());
            parameters.getBaseDirectory().set(getBaseDirectory());
        });
    }
}
