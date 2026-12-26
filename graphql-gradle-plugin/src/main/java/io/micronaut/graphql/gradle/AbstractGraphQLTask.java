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

import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.Directory;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.FileCollection;
import org.gradle.api.file.FileSystemLocation;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.IgnoreEmptyDirectories;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.work.DisableCachingByDefault;
import org.gradle.workers.WorkQueue;
import org.gradle.workers.WorkerExecutor;

import javax.inject.Inject;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * The base of the tasks that read a GraphQL schema. They run the generator in a worker whose class loader
 * holds {@link #getGeneratorClasspath()}, so that the generator and GraphQL Java stay off the build class path.
 *
 * @since 6.0.0
 */
@DisableCachingByDefault(because = "Abstract base task; subclasses declare cacheability")
public abstract class AbstractGraphQLTask extends DefaultTask {

    /**
     * @return the SDL files of the schema
     */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    @IgnoreEmptyDirectories
    public abstract ConfigurableFileCollection getSchemaFiles();

    /**
     * The tasks fail when a path given as a schema file has no SDL file. Gradle, which compares the files of
     * {@link #getSchemaFiles()} by their path in the directory given, does not see that a directory is empty,
     * that a file is missing, or that a file moved from one directory to another, and would take a task that
     * passed before for up to date.
     *
     * @return the paths of {@link #getSchemaFiles()}, whether they exist or not, and of the files in its
     * directories, relative to the base directory
     */
    @Input
    public Provider<List<String>> getSchemaLocations() {
        return locations(getSchemaFiles(), getBaseDirectory());
    }

    /**
     * @return the directory the paths in messages and reports are relative to, the project directory
     */
    @Internal
    public abstract DirectoryProperty getBaseDirectory();

    /**
     * @return the class path of the generator, by default the {@code graphqlGenerator} configuration
     */
    @Classpath
    public abstract ConfigurableFileCollection getGeneratorClasspath();

    /**
     * @return the worker executor
     */
    @Inject
    protected abstract WorkerExecutor getWorkerExecutor();

    /**
     * @return a work queue whose class loader holds the generator class path
     */
    protected WorkQueue workQueue() {
        return getWorkerExecutor().classLoaderIsolation(spec -> spec.getClasspath().from(getGeneratorClasspath()));
    }

    /**
     * @param files         a file collection
     * @param baseDirectory the base directory
     * @return the paths of the collection and of the files in its directories, relative to the base directory
     * also when they are outside it, so that builds in other directories can share their outputs
     */
    static Provider<List<String>> locations(FileCollection files, Provider<Directory> baseDirectory) {
        return files.getElements()
            .zip(files.getAsFileTree().getElements(), (given, contained) -> Stream.concat(given.stream(), contained.stream()).toList())
            .zip(baseDirectory, (locations, base) -> {
                Path basePath = path(base);
                return locations.stream()
                    .map(AbstractGraphQLTask::path)
                    // a path on another drive is not relative to the base directory
                    .map(path -> Objects.equals(path.getRoot(), basePath.getRoot()) ? basePath.relativize(path) : path)
                    .map(path -> path.toString().replace('\\', '/'))
                    .distinct()
                    .sorted()
                    .toList();
            });
    }

    private static Path path(FileSystemLocation location) {
        return location.getAsFile().toPath().toAbsolutePath().normalize();
    }
}
