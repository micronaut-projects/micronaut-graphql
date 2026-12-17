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

import io.micronaut.graphql.gradle.worker.GenerateClientAction;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.IgnoreEmptyDirectories;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/**
 * Generates Java records for the client operations: a record per operation with nested records for its
 * selections, plus the enums and input objects the operations use. Without operations or without schema
 * files it generates nothing and deletes the sources it generated before, the files that start with the
 * generator's marker, keeping any other file of the output directory.
 *
 * <p>Not cacheable: a restore from the build cache replaces the whole output directory, and Gradle keeps the
 * sources it did not write, such as one that replaces a generated file, only when its file system snapshot has
 * seen them.</p>
 *
 * @since 6.0.0
 */
@DisableCachingByDefault(because = "The output directory may hold sources that the generator did not write")
public abstract class GraphQLGenerateClientTask extends AbstractGraphQLTask {

    /**
     * @return the client operation documents; without any, the task deletes the sources it generated before.
     * Not {@code @SkipWhenEmpty}: Gradle would delete every output of the task itself, files the generator did
     * not write included
     */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    @IgnoreEmptyDirectories
    public abstract ConfigurableFileCollection getOperationFiles();

    /**
     * @return the package of the generated types
     */
    @Input
    public abstract Property<String> getPackageName();

    /**
     * @return whether to annotate the generated types with {@code @Serdeable}
     */
    @Input
    public abstract Property<Boolean> getSerdeable();

    /**
     * @return the Java types of scalars by scalar name
     */
    @Input
    public abstract MapProperty<String, String> getScalars();

    /**
     * @return the directory of the generated sources
     */
    @OutputDirectory
    public abstract DirectoryProperty getOutputDirectory();

    /**
     * Generates the sources.
     */
    @TaskAction
    public void generate() {
        workQueue().submit(GenerateClientAction.class, parameters -> {
            parameters.getSchemaFiles().from(getSchemaFiles());
            parameters.getOperationFiles().from(getOperationFiles());
            parameters.getOutputDirectory().set(getOutputDirectory());
            parameters.getPackageName().set(getPackageName());
            parameters.getSerdeable().set(getSerdeable());
            parameters.getScalars().set(getScalars());
            parameters.getBaseDirectory().set(getBaseDirectory());
        });
    }
}
