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
package io.micronaut.graphql.processor;

import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The SDL that a module compiles against: its own files, and those that the modules on its
 * classpath indexed, with the fields that their resolver methods resolve.
 *
 * @param ownFiles         the module's SDL files, by classpath path
 * @param externalFiles    the SDL files of the classpath, by classpath path
 * @param externalBindings   the fields resolved by the classpath's resolver methods
 * @param externalEnumValues the Java constants that the classpath's Java enums bind schema enum
 *                           values to, as {@code Enum.VALUE=CONSTANT}
 * @since 6.0.0
 */
record SchemaFiles(Map<String, String> ownFiles, Map<String, String> externalFiles, Set<String> externalBindings,
                   Set<String> externalEnumValues) {

    private static final String DEFAULT_DIR = "src/main/resources/graphql";
    private static final String RESOURCES = "resources";
    private static final String DEFAULT_PREFIX = "graphql";
    private static final List<String> EXTENSIONS = List.of(".graphqls", ".gqls", ".graphql");

    /**
     * @param path    the classpath path of a generated SDL file
     * @param content its content
     * @return these files, with the generated one among the module's own
     */
    SchemaFiles withOwnFile(String path, String content) {
        Map<String, String> own = new LinkedHashMap<>(ownFiles);
        own.put(path, content);
        Map<String, String> external = new LinkedHashMap<>(externalFiles);
        external.remove(path);
        return new SchemaFiles(own, external, externalBindings, externalEnumValues);
    }

    boolean isEmpty() {
        return ownFiles.isEmpty() && externalFiles.isEmpty();
    }

    /**
     * @return every SDL file, by classpath path
     */
    Map<String, String> allFiles() {
        Map<String, String> all = new LinkedHashMap<>(externalFiles);
        all.putAll(ownFiles);
        return all;
    }

    static SchemaFiles load(VisitorContext context) {
        Map<String, String> own = ownFiles(context);
        Map<String, String> external = new LinkedHashMap<>();
        for (String path : lines(context, "META-INF/" + GraphQLApiVisitor.SCHEMA_INDEX)) {
            if (!own.containsKey(path)) {
                String content = resource(context, path);
                if (content != null) {
                    external.put(path, content);
                }
            }
        }
        return new SchemaFiles(own, external, lines(context, "META-INF/" + GraphQLApiVisitor.BINDINGS_INDEX),
                lines(context, "META-INF/" + GraphQLApiVisitor.ENUM_VALUES_INDEX));
    }

    private static Map<String, String> ownFiles(VisitorContext context) {
        Path dir = schemaDir(context);
        Map<String, String> files = new LinkedHashMap<>();
        if (dir == null || !Files.isDirectory(dir)) {
            return files;
        }
        String prefix = resourcePrefix(dir);
        try (Stream<Path> paths = Files.walk(dir)) {
            List<Path> sdl = paths.filter(Files::isRegularFile)
                    .filter(path -> EXTENSIONS.stream().anyMatch(extension -> path.getFileName().toString().endsWith(extension)))
                    .sorted()
                    .toList();
            for (Path path : sdl) {
                String relative = dir.relativize(path).toString().replace('\\', '/');
                files.put(prefix.isEmpty() ? relative : prefix + "/" + relative, Files.readString(path, StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to read the GraphQL schema files in " + dir, e);
        }
        return files;
    }

    private static @Nullable Path schemaDir(VisitorContext context) {
        String option = context.getOptions().get(GraphQLApiVisitor.SCHEMA_DIR_OPTION);
        if (option == null) {
            option = System.getProperty(GraphQLApiVisitor.SCHEMA_DIR_OPTION);
        }
        Path projectDir = context.getProjectDir().orElse(null);
        if (option == null) {
            return projectDir == null ? null : projectDir.resolve(DEFAULT_DIR);
        }
        Path dir = Paths.get(option);
        if (dir.isAbsolute() || projectDir == null) {
            return dir.toAbsolutePath();
        }
        return projectDir.resolve(dir);
    }

    /**
     * @param dir the schema directory
     * @return the classpath path of the directory: its path below a {@code resources} directory,
     * or {@code graphql}
     */
    private static String resourcePrefix(Path dir) {
        List<String> names = new ArrayList<>();
        for (Path name : dir.normalize()) {
            names.add(name.toString());
        }
        int resources = names.lastIndexOf(RESOURCES);
        // Only treat 'resources' as a classpath root when it follows the standard src/<sourceSet>/resources layout.
        if (resources < 2 || !"src".equals(names.get(resources - 2))) {
            return DEFAULT_PREFIX;
        }
        return String.join("/", names.subList(resources + 1, names.size()));
    }

    private static Set<String> lines(VisitorContext context, String path) {
        Set<String> lines = new LinkedHashSet<>();
        for (URL url : classpathResources(context, path)) {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(url.openStream(), StandardCharsets.UTF_8))) {
                reader.lines()
                        .map(String::trim)
                        .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                        .forEach(lines::add);
            } catch (IOException e) {
                throw new UncheckedIOException("Unable to read " + url, e);
            }
        }
        return lines;
    }

    /**
     * Finds resources on the compile classpath. Where the compiler gives no access to its
     * classpath, the modules on it are not checked against.
     */
    private static Iterable<URL> classpathResources(VisitorContext context, String path) {
        try {
            return context.getClasspathResources(path);
        } catch (RuntimeException e) {
            context.warn("Unable to inspect compile classpath for " + path + ": " + e.getMessage(), null);
            return List.of();
        }
    }

    private static @Nullable String resource(VisitorContext context, String path) {
        Iterator<URL> urls = classpathResources(context, path).iterator();
        if (!urls.hasNext()) {
            return null;
        }
        try (InputStream stream = urls.next().openStream()) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to read " + path, e);
        }
    }
}
