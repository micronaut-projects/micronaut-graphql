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
package io.micronaut.dev.graphql;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class SchemaLinksTest {

    @TempDir
    Path root;

    private final SchemaLinks links = new SchemaLinks(file -> file.toString().endsWith(".graphqls"));
    private Path first;

    @BeforeEach
    void createLinks() throws IOException {
        first = link("graphql/first.graphqls");
        link("other.txt");
        Files.writeString(root.resolve("graphql/file.graphqls"), "type Query");
    }

    @Test
    void theResourcesAreLookedThroughOnce() throws IOException {
        assertEquals(List.of(first), links.in(Set.of(root)));

        Path second = link("graphql/second.graphqls");
        assertEquals(List.of(first), links.in(Set.of(root)), "The resources were looked through again");

        links.update(List.of(second, root.resolve("graphql/file.graphqls"), link("another.txt")));
        assertEquals(Set.of(first, second), Set.copyOf(links.in(Set.of(root))));
    }

    @Test
    void aLinkThatIsRemovedOrReplacedByAFileIsForgotten() throws IOException {
        Path second = link("graphql/second.graphqls");
        assertEquals(Set.of(first, second), Set.copyOf(links.in(Set.of(root))));

        Files.delete(first);
        Files.delete(second);
        Files.writeString(second, "type Query");
        links.update(List.of(first, second));
        assertEquals(List.of(), links.in(Set.of(root)));
    }

    @Test
    void aLinkIsFoundBesidesADirectoryThatCannotBeRead() throws IOException {
        assumeTrue(Files.getFileStore(root).supportsFileAttributeView(PosixFileAttributeView.class), "The file system has no permissions to take away");
        Path unreadable = Files.createDirectories(root.resolve("graphql/a"));
        Files.setPosixFilePermissions(unreadable, PosixFilePermissions.fromString("---------"));
        try {
            assumeFalse(Files.isReadable(unreadable), "The tests run as a user who reads every directory");
            assertEquals(List.of(first), links.in(Set.of(root)));
        } finally {
            Files.setPosixFilePermissions(unreadable, PosixFilePermissions.fromString("rwx------"));
        }
    }

    /**
     * @return A link to a file that is not there
     */
    private Path link(String name) throws IOException {
        Path link = root.resolve(name);
        Files.createDirectories(link.getParent());
        return Files.createSymbolicLink(link, Path.of("missing.sdl"));
    }
}
