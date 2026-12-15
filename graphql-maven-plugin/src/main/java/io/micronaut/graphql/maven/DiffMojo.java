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

import io.micronaut.graphql.generator.GeneratorMain;
import io.micronaut.graphql.generator.GraphQLSourceException;
import io.micronaut.graphql.generator.diff.SchemaDiffReport;
import io.micronaut.graphql.generator.diff.SchemaDiffer;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;

import java.io.File;
import java.nio.file.Path;
import java.util.List;

/**
 * Compares the schema with the baseline and fails on breaking changes, writing a text and a JSON report. The
 * goal does nothing while there is no baseline; once there is one, a schema without SDL files is reported as
 * the removal of every type of the baseline.
 *
 * @since 6.0.0
 */
@Mojo(name = "diff", defaultPhase = LifecyclePhase.VERIFY, threadSafe = true)
public class DiffMojo extends AbstractGraphQLMojo {

    /**
     * The schema baseline.
     */
    @Parameter(property = "graphql.baselineFile", defaultValue = "${project.basedir}/graphql/schema-baseline.graphqls")
    File baselineFile;

    /**
     * Whether the goal passes despite breaking changes.
     */
    @Parameter(property = "graphql.allowBreakingChanges", defaultValue = "false")
    boolean allowBreakingChanges;

    /**
     * The directory of the {@code schema-diff.txt} and {@code schema-diff.json} reports.
     */
    @Parameter(property = "graphql.reportDirectory", defaultValue = "${project.build.directory}/graphql/diff")
    File reportDirectory;

    /**
     * Compares the schema with the baseline.
     *
     * @throws MojoFailureException if the schema has breaking changes or is invalid
     */
    @Override
    public void execute() throws MojoFailureException {
        if (skip) {
            getLog().info("Skipping the GraphQL schema diff");
            return;
        }
        List<Path> schema = schemaSources();
        if (!baselineFile.isFile()) {
            getLog().info("No GraphQL schema baseline " + baselineFile + ", skipping the diff. Run the update-baseline goal to create it.");
            return;
        }
        SchemaDiffReport report;
        try {
            report = SchemaDiffer.diff(baselineFile.toPath(), schema, baseDirectory());
        } catch (GraphQLSourceException e) {
            throw new MojoFailureException(e.getMessage(), e);
        }
        GeneratorMain.writeReports(report, reportDirectory.toPath());
        if (report.hasBreakingChanges()) {
            if (allowBreakingChanges) {
                getLog().warn(report.toText());
            } else {
                throw new MojoFailureException(report.toText() + System.lineSeparator() + (hasSchemaFiles(schema)
                    ? "If the breaking changes are intended, run the update-baseline goal to accept them, or set allowBreakingChanges."
                    : "If the API was removed on purpose, delete the baseline " + report.baseline() + "."));
            }
        } else {
            getLog().info(report.toText());
        }
    }

    /**
     * @return the schema baseline
     */
    public File getBaselineFile() {
        return baselineFile;
    }

    /**
     * @return whether the goal passes despite breaking changes
     */
    public boolean isAllowBreakingChanges() {
        return allowBreakingChanges;
    }

    /**
     * @return the directory of the reports
     */
    public File getReportDirectory() {
        return reportDirectory;
    }
}
