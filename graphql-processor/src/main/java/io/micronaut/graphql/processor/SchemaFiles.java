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

import io.micronaut.graphql.annotation.GraphQLModule;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The SDL that a module compiles against: its own files, and those of the modules it depends on,
 * with the fields that their resolver methods resolve. Each module compiled with the processor
 * describes them in a class it generates, which the compilations of the modules that depend on it
 * find on their classpath.
 *
 * @param ownFiles           the module's SDL files, by classpath path
 * @param externalFiles      the SDL files of the dependencies
 * @param externalBindings   the fields resolved by the dependencies' resolver methods
 * @param externalEnumValues the Java constants that the dependencies' Java enums bind schema enum
 *                           values to, as {@code Enum.VALUE=CONSTANT}
 * @since 6.0.0
 */
record SchemaFiles(Map<String, String> ownFiles, List<Fragment> externalFiles, Set<String> externalBindings,
                   Set<String> externalEnumValues) {

    /**
     * The name of this module in messages.
     */
    static final String THIS_MODULE = "this module";

    private static final String DEFAULT_DIR = "src/main/resources/graphql";
    private static final String RESOURCES = "resources";
    private static final String DEFAULT_PREFIX = "graphql";
    private static final List<String> EXTENSIONS = List.of(".graphqls", ".gqls", ".graphql");

    boolean isEmpty() {
        return ownFiles.isEmpty() && externalFiles.isEmpty();
    }

    /**
     * @return every SDL file: those of the dependencies, then the module's own
     */
    List<Fragment> allFiles() {
        List<Fragment> all = new ArrayList<>(externalFiles);
        ownFiles.forEach((path, content) -> all.add(new Fragment(THIS_MODULE, path, content)));
        return all;
    }

    /**
     * @param context   the visitor context
     * @param ownModule the name of the class that describes this module, which a later round of
     *                  the compilation may already see
     * @return the SDL of the module and its dependencies
     */
    static SchemaFiles load(VisitorContext context, String ownModule) {
        Map<String, String> own = ownFiles(context);
        List<Fragment> external = new ArrayList<>();
        Set<String> bindings = new LinkedHashSet<>();
        Set<String> enumValues = new LinkedHashSet<>();
        List<ClassElement> modules = new ArrayList<>(List.of(context.getClassElements(GraphQLModule.PACKAGE, GraphQLModule.class.getName())));
        modules.sort(Comparator.comparing(ClassElement::getName));
        for (ClassElement module : modules) {
            if (module.getName().equals(ownModule)) {
                continue;
            }
            String name = module.stringValue(GraphQLModule.class, "name").orElse(module.getName());
            String[] files = module.stringValues(GraphQLModule.class, "files");
            int[] chunks = module.getValue(GraphQLModule.class, "chunks", int[].class).orElse(new int[0]);
            String[] schema = module.stringValues(GraphQLModule.class, "schema");
            int next = 0;
            for (int i = 0; i < files.length && i < chunks.length; i++) {
                StringBuilder content = new StringBuilder();
                for (int chunk = 0; chunk < chunks[i] && next < schema.length; chunk++) {
                    content.append(schema[next++]);
                }
                String path = files[i];
                String text = content.toString();
                // the same file, which the module compiles against as a dependency's, such as the
                // main SDL files that the test compilation of the module also finds
                if (text.equals(own.get(path))) {
                    own.remove(path);
                }
                external.add(new Fragment(name, path, text));
            }
            bindings.addAll(List.of(module.stringValues(GraphQLModule.class, "bindings")));
            enumValues.addAll(List.of(module.stringValues(GraphQLModule.class, "enumValues")));
        }
        return new SchemaFiles(own, external, bindings, enumValues);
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
        // only the options of this compilation: the system properties of the compiler's JVM can be
        // those of another compilation that runs in it at the same time
        String option = ProcessorOptions.get(context, GraphQLApiVisitor.SCHEMA_DIR_OPTION);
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

    /**
     * An SDL file of a module.
     *
     * @param module  the module, for messages
     * @param path    the classpath path of the file
     * @param content the content of the file
     */
    record Fragment(String module, String path, String content) {
    }
}
