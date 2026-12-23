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
import java.net.MalformedURLException;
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
 * runtime builds the schema from the classes that the annotation processor generated, so an SDL
 * file that changed, was added or was deleted since the compilation, such as when a build tool or
 * an IDE copies the resources without recompiling the classes, would otherwise be silently
 * ignored.
 *
 * <p>A file at a path that a module lists is stale when its content is that of no module that
 * lists the path: a file that another module shadows, as in an application packaged as a single
 * jar, has the content of that module. A file is new when it is in the schema directory of a module,
 * the root of the classpath included, in the classpath entry that holds the module's files, and no
 * module lists its path: a directory of the same name in another entry, such as that of another
 * module whose schema directory contains it, is not the module's, and when several entries hold
 * as many of the module's files, none is scanned. A file is deleted when no
 * resource has its path, though another file of the same module is on the classpath.</p>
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
        List<String> problems = problems(classLoader, modules);
        if (!problems.isEmpty()) {
            throw new ConfigurationException("The GraphQL schema files on the classpath are not those that the application was"
                    + " compiled with, whose schema it would build: " + String.join("; ", problems) + ". Recompile the module (the"
                    + " annotation processor reads the SDL files, which are no sources: declare the schema directory as an input"
                    + " of the compilation, as the guide shows), or set " + GraphQLSchemaConfiguration.CHECK_FILES_CONFIG
                    + " to false to build the schema it was compiled with regardless");
        }
    }

    /**
     * @param classLoader the class loader
     * @param modules     the modules on the classpath
     * @return what differs between the SDL files on the classpath and those that the modules were
     * compiled with, empty if nothing does
     */
    static List<String> problems(ClassLoader classLoader, List<GraphQLModules> modules) {
        Map<String, Set<String>> hashes = new LinkedHashMap<>();
        Map<String, Set<String>> owners = new LinkedHashMap<>();
        for (GraphQLModules module : modules) {
            for (GraphQLModules.SchemaFile file : module.files()) {
                hashes.computeIfAbsent(file.path(), path -> new LinkedHashSet<>()).add(file.sha256());
                owners.computeIfAbsent(file.path(), path -> new TreeSet<>()).add(module.id());
            }
        }
        Map<String, List<URL>> resources = new LinkedHashMap<>();
        for (String path : hashes.keySet()) {
            resources.put(path, resources(classLoader, path));
        }
        List<String> problems = new ArrayList<>(changedFiles(hashes, owners, resources));
        Set<String> added = new LinkedHashSet<>();
        for (GraphQLModules module : modules) {
            problems.addAll(deletedFiles(module, resources));
            added.addAll(addedFiles(classLoader, module, hashes.keySet()));
        }
        problems.addAll(added);
        return problems;
    }

    private static List<String> changedFiles(Map<String, Set<String>> hashes, Map<String, Set<String>> owners, Map<String, List<URL>> resources) {
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, Set<String>> entry : hashes.entrySet()) {
            String path = entry.getKey();
            for (URL url : resources.get(path)) {
                if (!entry.getValue().contains(sha256(url))) {
                    problems.add(path + ", at " + url + ", has changed since " + modules(owners.get(path)) + " compiled");
                }
            }
        }
        return problems;
    }

    private static List<String> deletedFiles(GraphQLModules module, Map<String, List<URL>> resources) {
        List<String> problems = new ArrayList<>();
        boolean present = module.files().stream().anyMatch(file -> !resources.get(file.path()).isEmpty());
        for (GraphQLModules.SchemaFile file : module.files()) {
            if (present && resources.get(file.path()).isEmpty()) {
                problems.add(file.path() + " was deleted since " + modules(Set.of(module.id())) + " compiled");
            }
        }
        return problems;
    }

    /**
     * @param listed the paths of the files of every module
     */
    private static List<String> addedFiles(ClassLoader classLoader, GraphQLModules module, Set<String> listed) {
        List<String> problems = new ArrayList<>();
        List<String> own = module.files().stream().map(GraphQLModules.SchemaFile::path).toList();
        for (String dir : directories(own, module.root())) {
            for (Path root : ownEntries(classLoader, module, dir)) {
                for (String path : sdlFiles(root, dir)) {
                    if (!listed.contains(path)) {
                        problems.add(path + ", at " + root.resolve(relative(path, dir)).toUri() + ", was added since the module compiled");
                    }
                }
            }
        }
        return problems;
    }

    /**
     * @return the directories of the classpath entries that hold the files of a module, as it
     * compiled them, in a directory: a directory of the same name in another entry holds the files of
     * another module, or none, and another module may index a file of the same name with other
     * content. Of several entries, the one that holds the most of its files, or none when several
     * hold as many, as when another module packages a copy of the module's only file: which of
     * them is the module's cannot be told, and scanning another module's would take its files
     * for added ones
     */
    private static List<Path> ownEntries(ClassLoader classLoader, GraphQLModules module, String dir) {
        List<Path> entries = new ArrayList<>();
        int most = 0;
        for (URL url : resources(classLoader, dir)) {
            Path root = directory(url);
            if (root == null) {
                continue;
            }
            int held = heldFiles(root, module, dir);
            if (held > 0 && held >= most) {
                if (held > most) {
                    entries.clear();
                    most = held;
                }
                entries.add(root);
            }
        }
        return entries.size() == 1 ? entries : List.of();
    }

    /**
     * @return how many files of a module, as it compiled them, a classpath entry holds in a directory
     */
    private static int heldFiles(Path root, GraphQLModules module, String dir) {
        int held = 0;
        for (GraphQLModules.SchemaFile file : module.files()) {
            if (isIn(file.path(), dir)) {
                Path path = root.resolve(relative(file.path(), dir));
                if (Files.isRegularFile(path) && file.sha256().equals(sha256(path))) {
                    held++;
                }
            }
        }
        return held;
    }

    private static String modules(Set<String> ids) {
        return ids.size() == 1 ? "the module " + ids.iterator().next() + " was" : "the modules " + String.join(", ", ids) + " were";
    }

    /**
     * @return the schema directory of a module, the empty path for the root of the classpath, and
     * the directories of those of its files outside it, none below another
     */
    private static Set<String> directories(List<String> paths, @Nullable String schemaDirectory) {
        Set<String> parents = new TreeSet<>();
        if (schemaDirectory != null) {
            parents.add(schemaDirectory);
        }
        for (String path : paths) {
            int slash = path.lastIndexOf('/');
            if (slash > 0 && (schemaDirectory == null || !isIn(path, schemaDirectory))) {
                parents.add(path.substring(0, slash));
            }
        }
        Set<String> directories = new TreeSet<>();
        for (String parent : parents) {
            if (directories.stream().noneMatch(dir -> isIn(parent, dir))) {
                directories.add(parent);
            }
        }
        return directories;
    }

    private static boolean isIn(String path, String dir) {
        return dir.isEmpty() || path.startsWith(dir + "/");
    }

    private static String relative(String path, String dir) {
        if (dir.isEmpty()) {
            return path;
        }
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
                    .map(path -> (dir.isEmpty() ? "" : dir + "/") + root.relativize(path).toString().replace('\\', '/'))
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

    private static String sha256(Path path) {
        try {
            return sha256(path.toUri().toURL());
        } catch (MalformedURLException e) {
            throw new UncheckedIOException("Unable to read the GraphQL schema file " + path, e);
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
