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
import io.micronaut.graphql.generator.SchemaLoader;
import io.micronaut.graphql.generator.diff.SchemaBaseline;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;

import java.io.File;

/**
 * Writes the schema baseline from the current schema, to create it or to accept changes. Run it directly:
 * {@code mvn micronaut-graphql:update-baseline} (after {@code compile} for a code-first schema).
 *
 * @since 6.0.0
 */
@Mojo(name = "update-baseline", threadSafe = true)
public class UpdateBaselineMojo extends AbstractGraphQLMojo {

    /**
     * The schema baseline to write.
     */
    @Parameter(property = "graphql.baselineFile", defaultValue = "${project.basedir}/graphql/schema-baseline.graphqls")
    File baselineFile;

    /**
     * Writes the baseline.
     *
     * @throws MojoFailureException if the schema is invalid
     */
    @Override
    public void execute() throws MojoFailureException {
        if (skip) {
            getLog().info("Skipping the GraphQL schema baseline update");
            return;
        }
        try {
            SchemaBaseline.write(SchemaLoader.loadOrFail(schemaSources(), baseDirectory()), baselineFile.toPath());
        } catch (GraphQLSourceException e) {
            throw new MojoFailureException(e.getMessage(), e);
        }
        getLog().info("Wrote the GraphQL schema baseline " + baselineFile);
    }

    /**
     * @return the schema baseline
     */
    public File getBaselineFile() {
        return baselineFile;
    }
}
