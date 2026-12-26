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
package io.micronaut.graphql.generator;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Expands the files and directories given to the generator into the GraphQL files they contain and computes
 * the paths shown in reports.
 *
 * @since 6.0.0
 */
public final class SourceFiles {

    /**
     * The extensions of SDL files, the same as the ones the annotation processor reads.
     */
    public static final List<String> SCHEMA_EXTENSIONS = List.of(".graphqls", ".gqls", ".graphql");

    /**
     * The extensions of operation documents.
     */
    public static final List<String> OPERATION_EXTENSIONS = List.of(".graphql", ".gql");

    private SourceFiles() {
    }

    /**
     * Expands files and directories into the files they contain that have one of the extensions. Files given
     * explicitly are kept whatever their extension, missing paths are ignored, and the result is sorted within
     * each directory so that it does not depend on the file system.
     *
     * @param sources    the files and directories
     * @param extensions the extensions of the files to collect from directories
     * @return the files, without duplicates
     */
    public static List<Path> expand(Collection<Path> sources, Collection<String> extensions) {
        Set<Path> files = new LinkedHashSet<>();
        for (Path source : sources) {
            Path normalized = source.toAbsolutePath().normalize();
            if (Files.isDirectory(normalized)) {
                try (Stream<Path> walk = Files.walk(normalized)) {
                    walk.filter(Files::isRegularFile)
                        .filter(file -> hasExtension(file, extensions))
                        .sorted()
                        .forEach(files::add);
                } catch (IOException e) {
                    throw new UncheckedIOException("Unable to list " + normalized + ": " + e.getMessage(), e);
                }
            } else if (Files.isRegularFile(normalized)) {
                files.add(normalized);
            }
        }
        return new ArrayList<>(files);
    }

    /**
     * Finds the files and directories that {@link #expand(Collection, Collection)} gives no file for: the
     * paths that do not exist, and the directories without a file that has one of the extensions.
     *
     * @param sources    the files and directories
     * @param extensions the extensions of the files to collect from directories
     * @return the files and directories without a file, as given
     */
    static List<Path> withoutFiles(Collection<Path> sources, Collection<String> extensions) {
        return sources.stream()
            .filter(source -> expand(List.of(source), extensions).isEmpty())
            .distinct()
            .toList();
    }

    /**
     * Computes the path shown for a file in problems and reports: relative to the base directory when the
     * file is inside it, with forward slashes.
     *
     * @param file    the file
     * @param baseDir the base directory, or {@code null} to show absolute paths
     * @return the display path
     */
    public static String displayName(Path file, @Nullable Path baseDir) {
        Path absolute = file.toAbsolutePath().normalize();
        if (baseDir != null) {
            Path base = baseDir.toAbsolutePath().normalize();
            if (absolute.startsWith(base)) {
                return base.relativize(absolute).toString().replace('\\', '/');
            }
        }
        return absolute.toString().replace('\\', '/');
    }

    /**
     * Reads a file as UTF-8.
     *
     * @param file the file
     * @return the content
     */
    static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to read " + file + ": " + e.getMessage(), e);
        }
    }

    private static boolean hasExtension(Path file, Collection<String> extensions) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        return extensions.stream().anyMatch(name::endsWith);
    }
}
