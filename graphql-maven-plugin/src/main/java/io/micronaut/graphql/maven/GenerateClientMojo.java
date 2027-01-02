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
import io.micronaut.graphql.generator.SourceFiles;
import io.micronaut.graphql.generator.client.ClientGenerator;
import io.micronaut.graphql.generator.client.ClientGeneratorConfig;
import io.micronaut.graphql.generator.client.NullabilityMode;
import org.apache.maven.artifact.DependencyResolutionRequiredException;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Generates Java records for the client operations and adds them to the compile source roots: a record per
 * operation with nested records for its selections, plus the enums and input objects the operations use. It
 * reads the schema of {@code clientSchemaFiles}, or of {@code schemaDirectory} (or {@code schemaFiles}) even in
 * code-first projects, because it runs before the compilation.
 *
 * <p>Executions may share an output directory when each generates its own package. An execution deletes
 * only the sources it generated before, which it lists in a file of the output directory named after the
 * execution, and keeps those that the list of another execution names, such as a package that another
 * execution took over.</p>
 *
 * @since 6.0.0
 */
@Mojo(name = "generate-client", defaultPhase = LifecyclePhase.GENERATE_SOURCES, threadSafe = true,
    requiresDependencyResolution = ResolutionScope.COMPILE)
public class GenerateClientMojo extends AbstractGraphQLMojo {

    private static final String GENERATED_LIST_PREFIX = ".micronaut-graphql-client-";
    private static final String GENERATED_LIST_SUFFIX = ".files";

    /**
     * SDL files or directories of the schema of the API the client operations call, when it is not the schema of
     * the application ({@code schemaFiles} or {@code schemaDirectory}).
     */
    @Parameter
    List<File> clientSchemaFiles = List.of();

    /**
     * The directory of the client operation documents ({@code .graphql} and {@code .gql}).
     */
    @Parameter(property = "graphql.operationsDirectory", defaultValue = "${project.basedir}/src/main/graphql")
    File operationsDirectory;

    /**
     * The package of the generated types.
     */
    @Parameter(property = "graphql.packageName", defaultValue = ClientGeneratorConfig.DEFAULT_PACKAGE)
    String packageName = ClientGeneratorConfig.DEFAULT_PACKAGE;

    /**
     * Whether to annotate the generated types with {@code @Serdeable}; the project then needs
     * {@code micronaut-serde-jackson}.
     */
    @Parameter(property = "graphql.serdeable", defaultValue = "true")
    boolean serdeable = true;

    /**
     * The Java types of scalars by scalar name or {@code Type.field}, overriding classpath
     * {@code META-INF/micronaut/graphql/scalars.properties} descriptors and the defaults of the built-in scalars;
     * scalars without mapping are generated as {@code Object} unless {@code failOnUnmappedScalars} is {@code true}.
     */
    @Parameter
    Map<String, String> scalars = Map.of();

    /**
     * The nullability annotation mode ({@code JSPECIFY} or {@code NONE}).
     */
    @Parameter(property = "graphql.nullability", defaultValue = "JSPECIFY")
    String nullability = "JSPECIFY";

    /**
     * Whether an unmapped custom scalar fails generation instead of emitting {@code Object} with a warning.
     */
    @Parameter(property = "graphql.failOnUnmappedScalars", defaultValue = "false")
    boolean failOnUnmappedScalars;

    /**
     * The {@code ClientEmitter} style name.
     */
    @Parameter(property = "graphql.style", defaultValue = ClientGeneratorConfig.DEFAULT_STYLE)
    String style = ClientGeneratorConfig.DEFAULT_STYLE;

    /**
     * The directory of the generated sources.
     */
    @Parameter(property = "graphql.outputDirectory", defaultValue = "${project.build.directory}/generated-sources/graphql")
    File outputDirectory;

    /**
     * The execution, whose id names the list of the sources it generated.
     */
    @Parameter(defaultValue = "${mojoExecution}", readonly = true)
    MojoExecution mojoExecution;

    /**
     * Generates the sources.
     *
     * @throws MojoFailureException if the schema or the operations are invalid
     */
    @Override
    public void execute() throws MojoFailureException {
        if (skip) {
            getLog().info("Skipping the GraphQL client generation");
            return;
        }
        Path generatedList = outputDirectory.toPath().resolve(generatedListName(executionId()));
        List<Path> previous = readGenerated(generatedList);
        List<Path> otherExecutions = generatedByOtherExecutions(generatedList);
        if (SourceFiles.expand(List.of(operationsDirectory.toPath()), SourceFiles.OPERATION_EXTENSIONS).isEmpty()) {
            // the operations were removed: the sources generated from them must not be compiled, while those
            // of another execution that shares the output directory stay
            List<Path> deleted = ClientGenerator.clean(previous, otherExecutions);
            deleteGeneratedList(generatedList);
            getLog().info("No GraphQL operations in " + operationsDirectory + ", skipping the client generation"
                + (deleted.isEmpty() ? "" : " and deleting the " + deleted.size() + " source file(s) generated before"));
            return;
        }
        List<Path> schema = Stream.of(paths(clientSchemaFiles), paths(schemaFiles), List.of(schemaDirectory.toPath()))
            .filter(sources -> !sources.isEmpty())
            .findFirst()
            .orElseThrow();
        ClientGenerator.Result result;
        try {
            Map<String, String> classpathScalars = loadProjectScalars();
            result = ClientGenerator.generate(new ClientGeneratorConfig(schema, List.of(operationsDirectory.toPath()),
                outputDirectory.toPath(), packageName, serdeable, scalars == null ? Map.of() : scalars, baseDirectory(),
                NullabilityMode.parse(nullability), failOnUnmappedScalars, style), classpathScalars);
        } catch (GraphQLSourceException e) {
            throw new MojoFailureException(e.getMessage(), e);
        }
        // the sources this execution generated before in another package, which the generation did not replace,
        // unless another execution generates them now
        List<Path> keep = new ArrayList<>(result.files());
        keep.addAll(otherExecutions);
        ClientGenerator.clean(previous, keep);
        writeGenerated(generatedList, result.files());
        result.warnings().forEach(warning -> getLog().warn(warning));
        project.addCompileSourceRoot(outputDirectory.getAbsolutePath());
        getLog().info("Generated " + result.files().size() + " GraphQL client source file(s) in " + outputDirectory);
    }

    /**
     * Reads the scalars of the dependencies of the project, and not those of its own output directory: at
     * this point of the build, it has the resources of the build before, if any.
     */
    private Map<String, String> loadProjectScalars() {
        List<String> elements;
        try {
            elements = project.getCompileClasspathElements();
        } catch (DependencyResolutionRequiredException e) {
            getLog().warn("Unable to inspect compile classpath for " + ClientGeneratorConfig.SCALARS_RESOURCE + ": " + e.getMessage());
            return Map.of();
        }
        if (elements == null || elements.isEmpty()) {
            return Map.of();
        }
        List<URL> urls = new ArrayList<>(elements.size());
        String ownOutput = project.getBuild().getOutputDirectory();
        for (String element : elements) {
            if (element == null || element.equals(ownOutput)) {
                continue;
            }
            try {
                urls.add(Path.of(element).toUri().toURL());
            } catch (MalformedURLException e) {
                getLog().warn("Skipping invalid classpath entry " + element + ": " + e.getMessage());
            }
        }
        try (URLClassLoader loader = new URLClassLoader(urls.toArray(URL[]::new), null)) {
            return new LinkedHashMap<>(ClientGeneratorConfig.loadClasspathScalars(loader));
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to scan compile classpath for " + ClientGeneratorConfig.SCALARS_RESOURCE, e);
        }
    }

    private String executionId() {
        String id = mojoExecution == null ? null : mojoExecution.getExecutionId();
        return id == null || id.isBlank() ? "default" : id;
    }

    /**
     * @param executionId the id of an execution
     * @return the name of the file that lists the sources the execution generated: the readable part of the id
     * and a digest of the whole id, lowercase, so that ids that differ only in case or in characters a file
     * name cannot hold get files of their own, also on a case-insensitive file system
     */
    static String generatedListName(String executionId) {
        return GENERATED_LIST_PREFIX + executionName(executionId) + GENERATED_LIST_SUFFIX;
    }

    private List<Path> generatedByOtherExecutions(Path generatedList) {
        Path directory = outputDirectory.toPath();
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(directory)) {
            return files.filter(file -> {
                    String name = file.getFileName().toString();
                    return name.startsWith(GENERATED_LIST_PREFIX) && name.endsWith(GENERATED_LIST_SUFFIX)
                        && !file.getFileName().equals(generatedList.getFileName());
                })
                .flatMap(file -> readGenerated(file).stream())
                .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to list " + directory + ": " + e.getMessage(), e);
        }
    }

    private List<Path> readGenerated(Path generatedList) {
        if (!Files.isRegularFile(generatedList)) {
            return List.of();
        }
        try {
            Path directory = outputDirectory.toPath().toAbsolutePath().normalize();
            return Files.readAllLines(generatedList).stream()
                .filter(line -> !line.isBlank())
                .map(directory::resolve)
                .map(Path::normalize)
                .filter(file -> file.startsWith(directory))
                .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to read " + generatedList + ": " + e.getMessage(), e);
        }
    }

    private void writeGenerated(Path generatedList, List<Path> files) {
        Path directory = outputDirectory.toPath().toAbsolutePath().normalize();
        try {
            Files.write(generatedList, files.stream()
                .map(file -> directory.relativize(file.toAbsolutePath().normalize()).toString().replace('\\', '/'))
                .sorted()
                .toList());
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to write " + generatedList + ": " + e.getMessage(), e);
        }
    }

    private static void deleteGeneratedList(Path generatedList) {
        try {
            Files.deleteIfExists(generatedList);
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to delete " + generatedList + ": " + e.getMessage(), e);
        }
    }

    /**
     * @return the SDL files of the schema the client operations are written for, empty for the schema of the
     * application
     */
    public List<File> getClientSchemaFiles() {
        return clientSchemaFiles;
    }

    /**
     * @return the directory of the client operation documents
     */
    public File getOperationsDirectory() {
        return operationsDirectory;
    }

    /**
     * @return the package of the generated types
     */
    public String getPackageName() {
        return packageName;
    }

    /**
     * @return whether the generated types are annotated with {@code @Serdeable}
     */
    public boolean isSerdeable() {
        return serdeable;
    }

    /**
     * @return the Java types of scalars by scalar name or {@code Type.field}
     */
    public Map<String, String> getScalars() {
        return scalars;
    }

    /**
     * @return the nullability annotation mode
     */
    public String getNullability() {
        return nullability;
    }

    /**
     * @return whether unmapped custom scalars fail generation
     */
    public boolean isFailOnUnmappedScalars() {
        return failOnUnmappedScalars;
    }

    /**
     * @return the {@code ClientEmitter} style name
     */
    public String getStyle() {
        return style;
    }

    /**
     * @return the directory of the generated sources
     */
    public File getOutputDirectory() {
        return outputDirectory;
    }
}
