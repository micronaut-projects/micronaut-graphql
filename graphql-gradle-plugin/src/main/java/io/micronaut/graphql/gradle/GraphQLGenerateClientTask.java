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

import io.micronaut.graphql.generator.GraphQLSourceException;
import io.micronaut.graphql.generator.client.ClientGenerator;
import io.micronaut.graphql.generator.client.ClientGeneratorConfig;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.MapProperty;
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
 * Generates Java records for the client operations: a record per operation with nested records for its
 * selections, plus the enums and input objects the operations use. The task is skipped when there are no
 * operations or no schema files.
 *
 * @since 6.0.0
 */
@CacheableTask
public abstract class GraphQLGenerateClientTask extends AbstractGraphQLTask {

    /**
     * Creates the task.
     */
    public GraphQLGenerateClientTask() {
        onlyIf("the client schema files exist", task -> !((GraphQLGenerateClientTask) task).getSchemaFiles().isEmpty());
    }

    /**
     * @return the client operation documents; the task is skipped when there are none
     */
    @InputFiles
    @SkipWhenEmpty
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
        ClientGenerator.Result result;
        try {
            result = ClientGenerator.generate(new ClientGeneratorConfig(
                paths(getSchemaFiles()),
                paths(getOperationFiles()),
                getOutputDirectory().get().getAsFile().toPath(),
                getPackageName().get(),
                getSerdeable().get(),
                getScalars().get(),
                baseDirectory()
            ));
        } catch (GraphQLSourceException e) {
            throw new GradleException(e.getMessage(), e);
        }
        result.warnings().forEach(warning -> getLogger().warn("warning: {}", warning));
        getLogger().info("Generated {} GraphQL client source file(s)", result.files().size());
    }
}
