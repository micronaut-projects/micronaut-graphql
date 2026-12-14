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
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.FileCollection;
import org.gradle.api.tasks.IgnoreEmptyDirectories;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;

import java.io.File;
import java.nio.file.Path;
import java.util.List;

/**
 * The base of the tasks that read a GraphQL schema.
 *
 * @since 6.0.0
 */
public abstract class AbstractGraphQLTask extends DefaultTask {

    /**
     * @return the SDL files of the schema
     */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    @IgnoreEmptyDirectories
    public abstract ConfigurableFileCollection getSchemaFiles();

    /**
     * @return the directory the paths in messages and reports are relative to, the project directory
     */
    @Internal
    public abstract DirectoryProperty getBaseDirectory();

    /**
     * @param files a file collection
     * @return the files of the collection, sorted
     */
    protected static List<Path> paths(FileCollection files) {
        return files.getFiles().stream()
            .map(File::toPath)
            .sorted()
            .toList();
    }

    /**
     * @return the directory the paths in messages and reports are relative to
     */
    protected Path baseDirectory() {
        return getBaseDirectory().get().getAsFile().toPath();
    }
}
