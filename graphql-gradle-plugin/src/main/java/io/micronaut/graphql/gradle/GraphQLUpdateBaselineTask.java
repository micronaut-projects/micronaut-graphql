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
import io.micronaut.graphql.generator.SchemaLoader;
import io.micronaut.graphql.generator.diff.SchemaBaseline;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.IgnoreEmptyDirectories;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.SkipWhenEmpty;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

import java.io.File;

/**
 * Writes the schema baseline from the current schema, to create it or to accept changes.
 *
 * @since 6.0.0
 */
@DisableCachingByDefault(because = "Writes the baseline into the source tree")
public abstract class GraphQLUpdateBaselineTask extends AbstractGraphQLTask {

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
     * @return the schema baseline to write
     */
    @OutputFile
    public abstract RegularFileProperty getBaselineFile();

    /**
     * Writes the baseline.
     */
    @TaskAction
    public void update() {
        File baseline = getBaselineFile().get().getAsFile();
        try {
            SchemaBaseline.write(SchemaLoader.loadOrFail(paths(getSchemaFiles()), baseDirectory()), baseline.toPath());
        } catch (GraphQLSourceException e) {
            throw new GradleException(e.getMessage(), e);
        }
        getLogger().lifecycle("Wrote the GraphQL schema baseline {}", baseline);
    }
}
