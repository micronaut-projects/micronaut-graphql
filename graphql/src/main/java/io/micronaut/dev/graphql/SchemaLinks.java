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

import io.micronaut.core.annotation.Internal;
import io.micronaut.dev.graphql.compile.SymbolicLinks;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * The symbolic links among the watched resources that are schema files by their own name. A resource root is looked
 * through once, when they are first asked for: the watches tell of a link that is added, changed or removed later, as of
 * any other resource, so that saving a file does not look through every resource.
 *
 * @author graemerocher
 * @since 6.0.0
 */
@Internal
final class SchemaLinks {

    private final Predicate<Path> schemaFile;
    private final Set<Path> searched = ConcurrentHashMap.newKeySet();
    private final Set<Path> links = ConcurrentHashMap.newKeySet();

    /**
     * @param schemaFile Whether a file is a schema file, by its name
     */
    SchemaLinks(Predicate<Path> schemaFile) {
        this.schemaFile = schemaFile;
    }

    /**
     * @param resources The resources that were changed or removed, any of which may be, or have been, a link
     */
    void update(Collection<Path> resources) {
        for (Path resource : resources) {
            if (!schemaFile.test(resource)) {
                continue;
            }
            // one that leads to no file is told of as removed
            if (Files.isSymbolicLink(resource)) {
                links.add(resource);
            } else {
                links.remove(resource);
            }
        }
    }

    /**
     * @param roots The resource roots
     * @return The links in them, also those to a file that is gone
     */
    List<Path> in(Collection<Path> roots) {
        for (Path root : roots) {
            if (searched.add(root)) {
                SymbolicLinks.in(root).stream().filter(schemaFile).forEach(links::add);
            }
        }
        return List.copyOf(links);
    }
}
