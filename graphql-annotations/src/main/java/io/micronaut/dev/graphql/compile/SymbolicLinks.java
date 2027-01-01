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
package io.micronaut.dev.graphql.compile;

import io.micronaut.core.annotation.Internal;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/**
 * Follows the symbolic links by which the annotation processor may read a file: the development runtime tells of a change
 * of the file, and not of the links to it.
 *
 * @author graemerocher
 * @since 6.0.0
 */
@Internal
public final class SymbolicLinks {

    /**
     * How many symbolic links to a file that is gone are followed: they may lead to each other.
     */
    private static final int MAX_LINKS = 8;

    private SymbolicLinks() {
    }

    /**
     * @param path A path
     * @return The path with its symbolic links followed. That of a file that was deleted, or of a link to one, is found by
     * the closest directory that is still there
     */
    public static Path follow(Path path) {
        return follow(path, MAX_LINKS);
    }

    /**
     * @param file A file, which may have been deleted
     * @param directory A directory, which may not exist
     * @return The symbolic links in the directory, or in one below it, that lead to the file
     */
    public static List<Path> to(Path file, Path directory) {
        List<Path> links = in(directory);
        if (links.isEmpty()) {
            return links;
        }
        Path target = follow(file);
        return links.stream().filter(link -> follow(link).equals(target)).toList();
    }

    /**
     * @param directory A directory, which may not exist
     * @return The symbolic links in the directory and in those below it, also those to a file that is gone
     */
    public static List<Path> in(Path directory) {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> paths = Files.walk(directory)) {
            return paths.filter(Files::isSymbolicLink).toList();
        } catch (IOException | UncheckedIOException _) {
            // deleted since
            return List.of();
        }
    }

    private static Path follow(Path path, int links) {
        Path absolute = path.toAbsolutePath();
        try {
            return absolute.toRealPath();
        } catch (IOException _) {
            Path directory = absolute.getParent();
            if (directory == null) {
                return absolute;
            }
            // the links of the directory are followed first: the parent of a linked one is that of where it leads to
            Path real = follow(directory, links).resolve(absolute.getFileName()).normalize();
            if (links > 0 && Files.isSymbolicLink(real)) {
                try {
                    // the file that it leads to was deleted
                    return follow(real.resolveSibling(Files.readSymbolicLink(real)), links - 1);
                } catch (IOException _) {
                    // deleted since
                    return real;
                }
            }
            return real;
        }
    }
}
