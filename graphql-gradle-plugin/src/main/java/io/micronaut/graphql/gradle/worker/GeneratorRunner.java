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
package io.micronaut.graphql.gradle.worker;

import io.micronaut.graphql.generator.GraphQLSourceException;
import io.micronaut.graphql.generator.GraphQLValidator;
import io.micronaut.graphql.generator.GeneratorMain;
import io.micronaut.graphql.generator.SchemaLoader;
import io.micronaut.graphql.generator.SourceFiles;
import io.micronaut.graphql.generator.client.ClientGenerator;
import io.micronaut.graphql.generator.client.ClientGeneratorConfig;
import io.micronaut.graphql.generator.client.NullabilityMode;
import io.micronaut.graphql.generator.diff.SchemaBaseline;
import io.micronaut.graphql.generator.diff.SchemaDiffReport;
import io.micronaut.graphql.generator.diff.SchemaDiffer;
import org.gradle.api.GradleException;
import org.gradle.api.file.FileCollection;
import org.gradle.api.logging.Logger;
import org.gradle.api.logging.Logging;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Runs the generator for the work actions, in the worker class loader.
 *
 * @since 6.0.0
 */
final class GeneratorRunner {

    private static final Logger LOG = Logging.getLogger(GeneratorRunner.class);

    private GeneratorRunner() {
    }

    static void validate(GraphQLWorkParameters parameters) {
        GraphQLValidator.Result result = GraphQLValidator.validate(paths(parameters.getSchemaFiles()),
            paths(parameters.getClientSchemaFiles()), paths(parameters.getOperationFiles()), baseDirectory(parameters));
        Path report = parameters.getReportFile().get().getAsFile().toPath();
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
        LOG.info("GraphQL validation: {} schema file(s), {} operation file(s), no problem",
            result.schemaFiles().size(), result.operationFiles().size());
    }

    static void diff(GraphQLWorkParameters parameters) {
        Path baseline = parameters.getBaselineFile().get().getAsFile().toPath();
        List<Path> schema = paths(parameters.getSchemaFiles());
        SchemaDiffReport report;
        try {
            report = SchemaDiffer.diff(baseline, schema, baseDirectory(parameters));
        } catch (GraphQLSourceException e) {
            throw new GradleException(e.getMessage());
        }
        GeneratorMain.writeReports(report, parameters.getReportDirectory().get().getAsFile().toPath());
        if (report.hasBreakingChanges()) {
            if (parameters.getAllowBreakingChanges().get()) {
                LOG.warn(report.toText());
            } else {
                throw new GradleException(report.toText() + System.lineSeparator() + (SourceFiles.expand(schema, SourceFiles.SCHEMA_EXTENSIONS).isEmpty()
                    ? "If the API was removed on purpose, delete the baseline " + report.baseline() + "."
                    : "If the breaking changes are intended, run the graphqlUpdateBaseline task to accept them, "
                        + "or set graphql.allowBreakingChanges = true."));
            }
        } else if (!report.changes().isEmpty()) {
            LOG.lifecycle(report.toText());
        }
    }

    static void updateBaseline(GraphQLWorkParameters parameters) {
        File baseline = parameters.getBaselineFile().get().getAsFile();
        List<Path> schema = paths(parameters.getSchemaFiles());
        // the files of the collection, which keeps the path of a configured file that was deleted
        if (SourceFiles.expand(schema, SourceFiles.SCHEMA_EXTENSIONS).isEmpty()) {
            LOG.warn("No GraphQL schema files: the baseline {} is kept; delete it if the API was removed on purpose",
                SourceFiles.displayName(baseline.toPath(), baseDirectory(parameters)));
            return;
        }
        try {
            SchemaBaseline.write(SchemaLoader.loadOrFail(schema, baseDirectory(parameters)), baseline.toPath());
        } catch (GraphQLSourceException e) {
            throw new GradleException(e.getMessage());
        }
        LOG.lifecycle("Wrote the GraphQL schema baseline {}", baseline);
    }

    static void generateClient(GraphQLWorkParameters parameters) {
        Path outputDirectory = parameters.getOutputDirectory().get().getAsFile().toPath();
        List<Path> schema = paths(parameters.getSchemaFiles());
        List<Path> operations = paths(parameters.getOperationFiles());
        int operationFiles = SourceFiles.expand(operations, SourceFiles.OPERATION_EXTENSIONS).size();
        // a configured schema that does not exist is not an empty collection: the generation fails, as with Maven
        if (schema.isEmpty() || operationFiles == 0) {
            // the schema or the operations were removed: the sources generated from them must not stay in the
            // source set, while the files of the output directory that the generator did not write are kept
            List<Path> deleted = ClientGenerator.clean(outputDirectory);
            if (operationFiles > 0) {
                LOG.warn("No GraphQL client schema files for the {} operation file(s), no client is generated: "
                    + "set graphql.client.schemaFiles to the schema of the API they call", operationFiles);
            }
            LOG.info("No GraphQL client schema or operation files: deleted {} previously generated source file(s)", deleted.size());
            return;
        }
        ClientGenerator.Result result;
        try {
            Map<String, String> classpathScalars = loadClasspathScalars(parameters.getScalarsClasspath());
            result = ClientGenerator.generate(new ClientGeneratorConfig(
                schema,
                operations,
                outputDirectory,
                parameters.getPackageName().get(),
                parameters.getSerdeable().get(),
                parameters.getScalars().get(),
                baseDirectory(parameters),
                NullabilityMode.parse(parameters.getNullability().get()),
                parameters.getFailOnUnmappedScalars().get(),
                parameters.getStyle().get()
            ), classpathScalars);
        } catch (GraphQLSourceException e) {
            throw new GradleException(e.getMessage());
        }
        // the output directory is the task's own: the sources of another package generated before go too
        ClientGenerator.clean(outputDirectory, result.files());
        result.warnings().forEach(warning -> LOG.warn("warning: {}", warning));
        LOG.info("Generated {} GraphQL client source file(s)", result.files().size());
    }

    private static Map<String, String> loadClasspathScalars(FileCollection classpath) {
        if (classpath.isEmpty()) {
            return Map.of();
        }
        List<URL> urls = new ArrayList<>();
        for (File file : classpath.getFiles()) {
            if (!file.exists()) {
                continue;
            }
            try {
                urls.add(file.toURI().toURL());
            } catch (MalformedURLException e) {
                throw new UncheckedIOException(e);
            }
        }
        if (urls.isEmpty()) {
            return Map.of();
        }
        try (URLClassLoader loader = new URLClassLoader(urls.toArray(URL[]::new), null)) {
            return ClientGeneratorConfig.loadClasspathScalars(loader);
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to scan compile classpath for " + ClientGeneratorConfig.SCALARS_RESOURCE, e);
        }
    }

    private static List<Path> paths(FileCollection files) {
        return files.getFiles().stream()
            .map(File::toPath)
            .sorted()
            .toList();
    }

    private static Path baseDirectory(GraphQLWorkParameters parameters) {
        return parameters.getBaseDirectory().get().getAsFile().toPath();
    }
}
