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
import org.gradle.api.tasks.TaskAction;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Generates Java sources for the client operations into an owned output directory: a record per operation
 * with nested records for its selections, plus the enums and input objects the operations use. Without
 * operations or without schema files it generates nothing and deletes the sources it generated before.
 *
 * <p>The task is cacheable and refuses to run if {@code outputDirectory} overlaps the project root,
 * {@code src}, schema inputs, or operation inputs.</p>
 *
 * @since 6.0.0
 */
@CacheableTask
public abstract class GraphQLGenerateClientTask extends AbstractGraphQLTask {

    /**
     * @return the client operation documents; without any, the task deletes the sources it generated before.
     * Not {@code @SkipWhenEmpty}: Gradle would skip cleanup when the last operation file is removed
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
     * @return the Java types of scalars by scalar name or {@code Type.field}
     */
    @Input
    public abstract MapProperty<String, String> getScalars();

    /**
     * @return the nullability annotation mode ({@code JSPECIFY} or {@code NONE})
     */
    @Input
    public abstract Property<String> getNullability();

    /**
     * @return whether unmapped custom scalars fail generation
     */
    @Input
    public abstract Property<Boolean> getFailOnUnmappedScalars();

    /**
     * @return the client emitter style name
     */
    @Input
    public abstract Property<String> getStyle();

    /**
     * @return the compile classpath searched for {@code META-INF/micronaut/graphql/scalars.properties} descriptors
     */
    @InputFiles
    @org.gradle.api.tasks.Classpath
    public abstract ConfigurableFileCollection getScalarsClasspath();

    /**
     * @return the directory of the generated sources
     */
    @OutputDirectory
    public abstract DirectoryProperty getOutputDirectory();

    /**
     * What the output directory overlaps, which the task refuses. The location of the output is no part of
     * the key of the build cache, from which Gradle would restore the sources into any directory without
     * running the task. A build that fails is not cached, so that the task always runs when there is an overlap.
     *
     * @return why the task cannot write to {@link #getOutputDirectory()}, or an empty string
     */
    @Input
    public String getOutputDirectoryOverlap() {
        File output = getOutputDirectory().get().getAsFile();
        File base = getBaseDirectory().get().getAsFile();
        if (contains(output, base)) {
            return overlap(output, "be or contain the project directory", base);
        }
        return Stream.of(
                overlaps(output, sourceDirectories(new File(base, "src")), "overlap the source directory"),
                overlaps(output, getSchemaFiles().getFiles().stream(), "overlap schema input"),
                overlaps(output, getOperationFiles().getFiles().stream(), "overlap operation input"))
            .flatMap(Function.identity())
            .findFirst()
            .orElse("");
    }

    /**
     * Generates the sources.
     */
    @TaskAction
    public void generate() {
        String overlap = getOutputDirectoryOverlap();
        if (!overlap.isEmpty()) {
            throw new GradleException(overlap);
        }
        workQueue().submit(GenerateClientAction.class, parameters -> {
            parameters.getSchemaFiles().from(getSchemaFiles());
            parameters.getOperationFiles().from(getOperationFiles());
            parameters.getOutputDirectory().set(getOutputDirectory());
            parameters.getPackageName().set(getPackageName());
            parameters.getSerdeable().set(getSerdeable());
            parameters.getScalars().set(getScalars());
            parameters.getNullability().set(getNullability());
            parameters.getFailOnUnmappedScalars().set(getFailOnUnmappedScalars());
            parameters.getStyle().set(getStyle());
            parameters.getScalarsClasspath().from(getScalarsClasspath());
            parameters.getBaseDirectory().set(getBaseDirectory());
        });
    }

    private static Stream<String> overlaps(File output, Stream<File> files, String what) {
        return files
            .filter(file -> contains(output, file) || contains(file, output))
            .map(file -> overlap(output, what, file));
    }

    private static String overlap(File output, String what, File file) {
        return "GraphQL client outputDirectory (" + output + ") must not " + what + " (" + file + ")";
    }

    /**
     * @return the directory, and those of the source sets and their languages in it, such as
     * {@code src/main/java}, as each may be a symbolic link to a directory elsewhere; links deeper in it
     * are not looked for, which would take a walk over all the sources in each build
     */
    private static Stream<File> sourceDirectories(File src) {
        return Stream.concat(Stream.of(src), directories(src).flatMap(set -> Stream.concat(Stream.of(set), directories(set))));
    }

    private static Stream<File> directories(File parent) {
        File[] directories = parent.listFiles(File::isDirectory);
        return directories == null ? Stream.empty() : Arrays.stream(directories);
    }

    /**
     * @return whether the directory is or contains the file, by the paths given or by those that they lead to
     * through symbolic links
     */
    private static boolean contains(File directory, File file) {
        return path(file).startsWith(path(directory)) || realPath(file).startsWith(realPath(directory));
    }

    private static Path path(File file) {
        return file.toPath().toAbsolutePath().normalize();
    }

    /**
     * @return the path without symbolic links; what does not exist yet is taken as it is
     */
    private static Path realPath(File file) {
        Path path = path(file);
        Path existing = path;
        while (existing != null && !Files.exists(existing)) {
            existing = existing.getParent();
        }
        if (existing == null) {
            return path;
        }
        try {
            return existing.toRealPath().resolve(existing.relativize(path));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
