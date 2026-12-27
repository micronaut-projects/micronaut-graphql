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

import io.micronaut.graphql.generator.SourceFiles;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

/**
 * The parameters shared by the goals that read a GraphQL schema.
 *
 * @since 6.0.0
 */
public abstract class AbstractGraphQLMojo extends AbstractMojo {

    /**
     * The directory, relative to the output directory of the build, under which the annotation processor writes
     * the schema it generates for a code-first module: {@code <module id>/schema.graphqls}.
     */
    public static final String GENERATED_SCHEMAS_DIRECTORY = "META-INF/micronaut/graphql/generated/";

    /**
     * The default pattern of the generated schema, which matches the schema of any module id.
     */
    public static final String DEFAULT_GENERATED_SCHEMA_PATH = GENERATED_SCHEMAS_DIRECTORY + "*/schema.graphqls";

    /**
     * The directory of the SDL files ({@code .graphqls}, {@code .gqls} and {@code .graphql}) of the schema.
     */
    @Parameter(property = "graphql.schemaDirectory", defaultValue = "${project.basedir}/src/main/resources/graphql")
    File schemaDirectory;

    /**
     * SDL files or directories to read instead of {@link #schemaDirectory}.
     */
    @Parameter
    List<File> schemaFiles = List.of();

    /**
     * Whether to read the schema the annotation processor generates from the {@code @GraphQLApi} classes
     * ({@link #generatedSchemaPath} in {@code target/classes}) instead of {@link #schemaDirectory}.
     */
    @Parameter(property = "graphql.codeFirst", defaultValue = "false")
    boolean codeFirst;

    /**
     * The id of the module whose generated schema to read, the value of the {@code micronaut.graphql.module}
     * annotation processor option; unset, the schema of any module is read.
     */
    @Parameter(property = "graphql.moduleId")
    String moduleId;

    /**
     * The glob pattern of the SDL file the annotation processor generates, relative to {@code target/classes}:
     * by default {@code META-INF/micronaut/graphql/generated/<module>/schema.graphqls}, where the annotation
     * processor names the directory after the module id, or {@value #DEFAULT_GENERATED_SCHEMA_PATH} without one.
     */
    @Parameter(property = "graphql.generatedSchemaPath")
    String generatedSchemaPath;

    /**
     * Skips the GraphQL goals.
     */
    @Parameter(property = "graphql.skip", defaultValue = "false")
    boolean skip;

    /**
     * The project.
     */
    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    MavenProject project;

    /**
     * @return the SDL files and directories of the schema
     */
    protected List<Path> schemaSources() {
        if (schemaFiles != null && !schemaFiles.isEmpty()) {
            return schemaFiles.stream().map(File::toPath).toList();
        }
        if (codeFirst) {
            return generatedSchemas(Path.of(project.getBuild().getOutputDirectory()), getGeneratedSchemaPath());
        }
        return List.of(schemaDirectory.toPath());
    }

    /**
     * Finds the schemas the annotation processor generated.
     *
     * @param outputDirectory the output directory of the build
     * @param pattern         the glob pattern of the schemas, relative to the output directory
     * @return the schemas, sorted
     */
    static List<Path> generatedSchemas(Path outputDirectory, String pattern) {
        if (!Files.isDirectory(outputDirectory)) {
            return List.of();
        }
        PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + pattern);
        try (Stream<Path> walk = Files.walk(outputDirectory)) {
            return walk.filter(Files::isRegularFile)
                .filter(file -> matcher.matches(Path.of(outputDirectory.relativize(file).toString().replace('\\', '/'))))
                .sorted()
                .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to search " + outputDirectory + ": " + e.getMessage(), e);
        }
    }

    /**
     * @param files the files and directories of a parameter, or {@code null}
     * @return their paths
     */
    static List<Path> paths(@Nullable List<File> files) {
        return files == null ? List.of() : files.stream().map(File::toPath).toList();
    }

    /**
     * @param sources files and directories
     * @return whether they contain SDL files
     */
    protected static boolean hasSchemaFiles(List<Path> sources) {
        return !SourceFiles.expand(sources, SourceFiles.SCHEMA_EXTENSIONS).isEmpty();
    }

    /**
     * @return the directory the paths in messages and reports are relative to, the base directory of the project
     */
    protected Path baseDirectory() {
        return project.getBasedir().toPath();
    }

    /**
     * @return the project
     */
    public MavenProject getProject() {
        return project;
    }

    /**
     * @return whether the goals are skipped
     */
    public boolean isSkip() {
        return skip;
    }

    /**
     * @return whether the schema is read from the SDL file generated by the annotation processor
     */
    public boolean isCodeFirst() {
        return codeFirst;
    }

    /**
     * @return the directory of the SDL files of the schema
     */
    public File getSchemaDirectory() {
        return schemaDirectory;
    }

    /**
     * @return the SDL files read instead of the schema directory
     */
    public List<File> getSchemaFiles() {
        return schemaFiles;
    }

    /**
     * @return the id of the module whose generated schema is read, or {@code null}
     */
    public String getModuleId() {
        return moduleId;
    }

    /**
     * @return the glob pattern of the generated SDL file, relative to the output directory
     */
    public String getGeneratedSchemaPath() {
        if (generatedSchemaPath != null && !generatedSchemaPath.isBlank()) {
            return generatedSchemaPath;
        }
        if (moduleId != null && !moduleId.isBlank()) {
            return GENERATED_SCHEMAS_DIRECTORY + generatedSchemaDirectory(moduleId) + "/schema.graphqls";
        }
        return DEFAULT_GENERATED_SCHEMA_PATH;
    }

    /**
     * @param moduleId the id of a module, as given to the annotation processor
     * @return the name of the directory that the annotation processor writes the schema of the module to: the id,
     * if it has only ASCII letters and digits, and otherwise the id with an underscore for each other character
     * and the start of its digest, as the {@code ModuleWriter} of the processor names it, which is not on the
     * class path of the plugin
     */
    private static String generatedSchemaDirectory(String moduleId) {
        StringBuilder name = new StringBuilder();
        boolean replaced = false;
        for (char c : moduleId.toCharArray()) {
            boolean kept = Character.isLetterOrDigit(c) && c < 128;
            name.append(kept ? c : '_');
            replaced |= !kept;
        }
        return replaced ? name + "_" + digest(moduleId, 4) : name.toString();
    }

    /**
     * @param executionId the id of an execution
     * @return the part of a file name that names the execution: the readable part of the id and a digest of the
     * whole id, lowercase, so that ids that differ only in case or in characters a file name cannot hold get files
     * of their own, also on a case-insensitive file system
     */
    static String executionName(String executionId) {
        return executionId.replaceAll("[^A-Za-z0-9._-]", "_") + "-" + digest(executionId, 8);
    }

    private static String digest(String text, int bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
