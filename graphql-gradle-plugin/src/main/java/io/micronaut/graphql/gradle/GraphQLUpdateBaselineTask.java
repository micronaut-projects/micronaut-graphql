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

import io.micronaut.graphql.gradle.worker.UpdateBaselineAction;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;


/**
 * Writes the schema baseline from the current schema, to create it or to accept changes. Without schema files
 * it keeps the baseline, so that {@code graphqlDiff} reports the removal of the API: it is not
 * {@code @SkipWhenEmpty}, for which Gradle would delete the baseline as an output of a previous run.
 *
 * @since 6.0.0
 */
@DisableCachingByDefault(because = "Writes the baseline into the source tree")
public abstract class GraphQLUpdateBaselineTask extends AbstractGraphQLTask {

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
        if (getSchemaFiles().isEmpty()) {
            getLogger().warn("No GraphQL schema files: the baseline {} is kept; delete it if the API was removed on purpose",
                getBaseDirectory().get().getAsFile().toPath().relativize(getBaselineFile().get().getAsFile().toPath())
                    .toString().replace('\\', '/'));
            setDidWork(false);
            return;
        }
        workQueue().submit(UpdateBaselineAction.class, parameters -> {
            parameters.getSchemaFiles().from(getSchemaFiles());
            parameters.getBaselineFile().set(getBaselineFile());
            parameters.getBaseDirectory().set(getBaseDirectory());
        });
    }
}
