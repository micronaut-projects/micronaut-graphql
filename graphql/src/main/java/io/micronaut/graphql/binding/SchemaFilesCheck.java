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
package io.micronaut.graphql.binding;

import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * Checks that the SDL files on the classpath are those that the modules were compiled with. The
 * runtime loads the copies that the annotation processor wrote, so an SDL file that changed, was
 * added or was deleted since the compilation, such as when a build tool or an IDE copies the
 * resources without recompiling the classes, would otherwise be silently ignored.
 *
 * <p>A file at a path that a module indexes is stale when its content is that of no module that
 * indexes the path: a file that another module shadows, as in an application packaged as a single
 * jar, has the content of that module. A file is new when it is in a classpath directory with SDL
 * files of a module, and no module indexes its path. A file is deleted when no resource has its
 * path, though another file of the same module is on the classpath.</p>
 *
 * @since 6.0.0
 */
@Internal
final class SchemaFilesCheck {

    private static final List<String> EXTENSIONS = List.of(".graphqls", ".gqls", ".graphql");

    private SchemaFilesCheck() {
    }

    /**
     * @param classLoader the class loader
     * @param modules     the modules on the classpath
     * @throws ConfigurationException if an SDL file is not the one a module was compiled with
     */
    static void check(ClassLoader classLoader, List<GraphQLModules> modules) {
        Map<String, Set<String>> hashes = new LinkedHashMap<>();
        Map<String, Set<String>> owners = new LinkedHashMap<>();
        Set<String> roots = new TreeSet<>();
        for (GraphQLModules module : modules) {
            if (module.root() != null && !module.files().isEmpty()) {
                roots.add(module.root());
            }
            for (GraphQLModules.SchemaFile file : module.files()) {
                hashes.computeIfAbsent(file.path(), path -> new LinkedHashSet<>()).add(file.sha256());
                owners.computeIfAbsent(file.path(), path -> new TreeSet<>()).add(module.id());
            }
        }
        List<String> problems = new ArrayList<>();
        Map<String, List<URL>> resources = new LinkedHashMap<>();
        for (Map.Entry<String, Set<String>> entry : hashes.entrySet()) {
            String path = entry.getKey();
            List<URL> urls = resources(classLoader, path);
            resources.put(path, urls);
            for (URL url : urls) {
                if (!entry.getValue().contains(sha256(url))) {
                    problems.add(path + ", at " + url + ", has changed since " + modules(owners.get(path)) + " compiled");
                }
            }
        }
        for (GraphQLModules module : modules) {
            boolean present = module.files().stream().anyMatch(file -> !resources.get(file.path()).isEmpty());
            for (GraphQLModules.SchemaFile file : module.files()) {
                if (present && resources.get(file.path()).isEmpty()) {
                    problems.add(file.path() + " was deleted since " + modules(Set.of(module.id())) + " compiled");
                }
            }
        }
        for (String dir : directories(hashes.keySet(), roots)) {
            for (URL url : resources(classLoader, dir)) {
                Path root = directory(url);
                if (root == null) {
                    continue;
                }
                for (String path : sdlFiles(root, dir)) {
                    if (!hashes.containsKey(path) && hashes.keySet().stream()
                            .anyMatch(indexed -> indexed.startsWith(dir + "/") && Files.isRegularFile(root.resolve(relative(indexed, dir))))) {
                        problems.add(path + ", at " + root.resolve(relative(path, dir)).toUri() + ", was added since the module compiled");
                    }
                }
            }
        }
        if (!problems.isEmpty()) {
            throw new ConfigurationException("The GraphQL schema files on the classpath are not those that the application was"
                    + " compiled with, whose copies it would load: " + String.join("; ", problems) + ". Recompile the module (the"
                    + " annotation processor reads the SDL files, which are no sources: declare the schema directory as an input"
                    + " of the compilation, as the guide shows), or set " + GraphQLSchemaConfiguration.CHECK_FILES_CONFIG
                    + " to false to load the copies regardless");
        }
    }

    private static String modules(Set<String> ids) {
        return ids.size() == 1 ? "the module " + ids.iterator().next() + " was" : "the modules " + String.join(", ", ids) + " were";
    }

    /**
     * @return the schema directories of the modules, and those of the indexed files, which an index
     * written before it recorded the schema directory names only by its files, none below another
     */
    private static Set<String> directories(Set<String> paths, Set<String> roots) {
        Set<String> parents = new TreeSet<>(roots);
        for (String path : paths) {
            int slash = path.lastIndexOf('/');
            if (slash > 0) {
                parents.add(path.substring(0, slash));
            }
        }
        Set<String> directories = new TreeSet<>();
        for (String parent : parents) {
            if (directories.stream().noneMatch(dir -> parent.startsWith(dir + "/"))) {
                directories.add(parent);
            }
        }
        return directories;
    }

    private static String relative(String path, String dir) {
        return path.startsWith(dir + "/") ? path.substring(dir.length() + 1) : path;
    }

    /**
     * @return the directory of a {@code file:} URL, or null for another, such as a jar entry
     */
    private static @Nullable Path directory(URL url) {
        if (!"file".equals(url.getProtocol())) {
            return null;
        }
        try {
            Path path = Paths.get(url.toURI());
            return Files.isDirectory(path) ? path : null;
        } catch (URISyntaxException | IllegalArgumentException e) {
            return null;
        }
    }

    private static List<String> sdlFiles(Path root, String dir) {
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(Files::isRegularFile)
                    .filter(path -> EXTENSIONS.stream().anyMatch(extension -> path.getFileName().toString().endsWith(extension)))
                    .map(path -> dir + "/" + root.relativize(path).toString().replace('\\', '/'))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to list the GraphQL schema files in " + root, e);
        }
    }

    private static List<URL> resources(ClassLoader classLoader, String path) {
        try {
            return Collections.list(classLoader.getResources(path));
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to find the GraphQL schema file " + path, e);
        }
    }

    private static String sha256(URL url) {
        try (InputStream stream = url.openStream()) {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(stream.readAllBytes()));
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to read the GraphQL schema file " + url, e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
