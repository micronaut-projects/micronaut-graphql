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
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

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
        Links links = new Links();
        try {
            Files.walkFileTree(directory, links);
        } catch (IOException _) {
            // deleted since
        }
        return List.copyOf(links.found);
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

    /**
     * Finds the links, whatever was deleted meanwhile or cannot be read.
     */
    private static final class Links extends SimpleFileVisitor<Path> {
        private final List<Path> found = new ArrayList<>();

        @Override
        public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
            if (attributes.isSymbolicLink()) {
                found.add(file);
            }
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFileFailed(Path file, IOException e) {
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult postVisitDirectory(Path directory, @Nullable IOException e) {
            return FileVisitResult.CONTINUE;
        }
    }
}
