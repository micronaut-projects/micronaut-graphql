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
        Path output = realPath(getOutputDirectory().get().getAsFile());
        Path base = realPath(getBaseDirectory().get().getAsFile());
        if (base.startsWith(output)) {
            return overlap(output, "be or contain the project directory", base);
        }
        Path src = realPath(base.resolve("src").toFile());
        if (overlaps(output, src)) {
            return overlap(output, "overlap the source directory", src);
        }
        for (File file : getSchemaFiles().getFiles()) {
            Path path = realPath(file);
            if (overlaps(output, path)) {
                return overlap(output, "overlap schema input", path);
            }
        }
        for (File file : getOperationFiles().getFiles()) {
            Path path = realPath(file);
            if (overlaps(output, path)) {
                return overlap(output, "overlap operation input", path);
            }
        }
        return "";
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
            parameters.getBaseDirectory().set(getBaseDirectory());
        });
    }

    private static String overlap(Path output, String what, Path path) {
        return "GraphQL client outputDirectory (" + output + ") must not " + what + " (" + path + ")";
    }

    /**
     * @return the path of the file that this one is, whatever symbolic links lead to it; what does not exist
     * yet is taken as it is
     */
    private static Path realPath(File file) {
        Path path = file.toPath().toAbsolutePath().normalize();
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

    private static boolean overlaps(Path a, Path b) {
        return a.startsWith(b) || b.startsWith(a);
    }
}
