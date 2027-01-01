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

import io.micronaut.graphql.annotation.GraphQLApi;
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
 * @param mode               how the module defines its schema
 * @param ownFiles           the module's SDL files, by classpath path
 * @param externalFiles      the SDL files of the dependencies
 * @param externalBindings   the fields resolved by the dependencies' resolver methods, with the
 *                           names of the modules that resolve each
 * @param externalModules    the classes that describe the modules on the classpath
 * @param externalEnumValues the Java constants that the dependencies' Java enums bind schema enum
 *                           values to, as {@code Enum.VALUE=CONSTANT}
 * @param root               the classpath path of the directory that the module's SDL files are read
 *                           from, which may have none, or null if the module has no such directory
 * @since 6.0.0
 */
record SchemaFiles(Mode mode, Map<String, String> ownFiles, List<Fragment> externalFiles, Map<String, Set<String>> externalBindings,
                   Set<String> externalEnumValues, List<String> externalModules, @Nullable String root) {

    /**
     * The name of this module in messages.
     */
    static final String THIS_MODULE = "this module";

    /**
     * The annotation processor option that sets how the module defines its schema:
     * {@value #SCHEMA_FIRST}, with SDL files that the processor must find, or {@value #CODE_FIRST},
     * with no SDL files of its own. By default the processor looks for the SDL files in the schema
     * directory, and fails when it cannot find that directory.
     */
    static final String MODE_OPTION = "micronaut.graphql.schema.mode";

    static final String SCHEMA_FIRST = "schema-first";
    static final String CODE_FIRST = "code-first";

    /**
     * How to set the option for a module with no SDL files, for messages.
     */
    private static final String CODE_FIRST_ADVICE = MODE_OPTION + " to " + CODE_FIRST + " if the module has none";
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
     * @param path    the classpath path of a generated SDL file
     * @param content its content
     * @return these files, with the generated one as the module's own
     */
    SchemaFiles withOwnFile(String path, String content) {
        Map<String, String> own = new LinkedHashMap<>(ownFiles);
        own.put(path, content);
        return new SchemaFiles(mode, own, externalFiles, externalBindings, externalEnumValues, externalModules, root);
    }

    /**
     * @param context   the visitor context
     * @param ownModule the name of the class that describes this module, which a later round of
     *                  the compilation may already see
     * @param apis      the names of the {@link GraphQLApi} classes of this module
     * @return the SDL of the module and its dependencies
     */
    static SchemaFiles load(VisitorContext context, String ownModule, Set<String> apis) {
        Mode mode = mode(context);
        Map<String, String> own = mode == Mode.CODE_FIRST ? new LinkedHashMap<>() : ownFiles(context, mode);
        // that of a module with no SDL file too, which one that is added there makes schema-first
        String root = mode == Mode.CODE_FIRST ? null : resourcePrefix(schemaDir(context));
        if (mode == null) {
            mode = own.isEmpty() ? Mode.CODE_FIRST : Mode.SCHEMA_FIRST;
        }
        List<Fragment> external = new ArrayList<>();
        Map<String, Set<String>> bindings = new LinkedHashMap<>();
        Set<String> enumValues = new LinkedHashSet<>();
        List<String> moduleClasses = new ArrayList<>();
        for (ClassElement module : externalModules(context, ownModule, apis)) {
            moduleClasses.add(module.getName());
            String name = module.stringValue(GraphQLModule.class, "name").orElse(module.getName());
            for (Fragment file : fragments(module, name)) {
                // the same file, which the module compiles against as a dependency's, such as the
                // main SDL files that the test compilation of the module also finds
                own.remove(file.path(), file.content());
                external.add(file);
            }
            for (String binding : module.stringValues(GraphQLModule.class, "bindings")) {
                bindings.computeIfAbsent(binding, coordinate -> new LinkedHashSet<>()).add(name);
            }
            enumValues.addAll(List.of(module.stringValues(GraphQLModule.class, "enumValues")));
        }
        // the files of a schema-first module that are all those of a dependency are in the directory of that one
        return new SchemaFiles(mode, own, external, bindings, enumValues, moduleClasses,
                mode == Mode.SCHEMA_FIRST && own.isEmpty() ? null : root);
    }

    /**
     * @return the classes on the classpath that describe the modules this one depends on, in the
     * order of their names
     */
    private static List<ClassElement> externalModules(VisitorContext context, String ownModule, Set<String> apis) {
        List<ClassElement> modules = new ArrayList<>();
        for (ClassElement module : context.getClassElements(GraphQLModule.PACKAGE, GraphQLModule.class.getName())) {
            if (module.getName().equals(ownModule)) {
                checkOwnModule(module, context, apis);
            } else {
                modules.add(module);
            }
        }
        modules.sort(Comparator.comparing(ClassElement::getName));
        return modules;
    }

    /**
     * Fails for the class of another module that has the name of this one. The class that a
     * compilation finds under its own name is otherwise its own, written by an earlier round or by
     * the last compilation, whose classes can be deleted or no longer be resolvers since.
     */
    private static void checkOwnModule(ClassElement module, VisitorContext context, Set<String> apis) {
        List<String> others = Stream.of(module.stringValues(GraphQLModule.class, "apis"))
                .filter(api -> !apis.contains(api))
                .filter(api -> context.getClassElement(api).filter(type -> type.hasStereotype(GraphQLApi.class)).isPresent())
                .toList();
        if (!others.isEmpty()) {
            throw new SchemaLocationException("Another module on the classpath, with the @GraphQLApi classes " + String.join(", ", others)
                    + ", is also named " + ProcessorOptions.get(context, ModuleWriter.MODULE_OPTION) + ". Give each module, and each source"
                    + " set, that has @GraphQLApi classes a name of its own with the annotation processor option " + ModuleWriter.MODULE_OPTION);
        }
    }

    /**
     * @param module the class that describes a module
     * @param name   the name of the module, for messages
     * @return the module's SDL files, each joined from the chunks that the class has it in
     */
    private static List<Fragment> fragments(ClassElement module, String name) {
        String[] files = module.stringValues(GraphQLModule.class, "files");
        int[] chunks = module.getValue(GraphQLModule.class, "chunks", int[].class).orElse(new int[0]);
        String[] schema = module.stringValues(GraphQLModule.class, "schema");
        List<Fragment> fragments = new ArrayList<>();
        int next = 0;
        for (int i = 0; i < files.length && i < chunks.length; i++) {
            StringBuilder content = new StringBuilder();
            for (int chunk = 0; chunk < chunks[i] && next < schema.length; chunk++) {
                content.append(schema[next++]);
            }
            fragments.add(new Fragment(name, files[i], content.toString()));
        }
        return fragments;
    }

    /**
     * @return the mode that the option sets, if any
     */
    private static @Nullable Mode mode(VisitorContext context) {
        String option = ProcessorOptions.get(context, MODE_OPTION);
        if (option == null || option.isBlank()) {
            return null;
        }
        for (Mode mode : Mode.values()) {
            if (mode.value().equals(option.trim())) {
                return mode;
            }
        }
        throw new SchemaLocationException("The annotation processor option " + MODE_OPTION + " is " + option + ", which is none of "
                + SCHEMA_FIRST + " and " + CODE_FIRST);
    }

    private static Map<String, String> ownFiles(VisitorContext context, @Nullable Mode mode) {
        Path dir = schemaDir(context);
        Map<String, String> files = new LinkedHashMap<>();
        boolean explicit = mode == Mode.SCHEMA_FIRST || ProcessorOptions.get(context, GraphQLApiVisitor.SCHEMA_DIR_OPTION) != null;
        if (!Files.isDirectory(dir)) {
            if (explicit) {
                throw new SchemaLocationException("The directory of the GraphQL schema files, " + dir + ", does not exist. Set the"
                        + " annotation processor option " + GraphQLApiVisitor.SCHEMA_DIR_OPTION + " to the directory of the module's"
                        + " SDL files, or " + CODE_FIRST_ADVICE);
            }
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
        if (files.isEmpty() && explicit) {
            throw new SchemaLocationException("The directory of the GraphQL schema files, " + dir + ", has no SDL file ("
                    + String.join(", ", EXTENSIONS) + "). Add the module's SDL files to it, or set the annotation processor option "
                    + CODE_FIRST_ADVICE);
        }
        return files;
    }

    /**
     * The directory of the module's SDL files. The processor does not guess: when it cannot find
     * the project directory, which some compilers do not give, such as Groovy's on a compilation
     * that is not clean, or an IDE's, and no option names the directory, the build fails, rather
     * than compile the module as if it had no SDL files.
     */
    private static Path schemaDir(VisitorContext context) {
        // only the options of this compilation: the system properties of the compiler's JVM can be
        // those of another compilation that runs in it at the same time
        String option = ProcessorOptions.get(context, GraphQLApiVisitor.SCHEMA_DIR_OPTION);
        Path projectDir = context.getProjectDir().orElse(null);
        if (option == null) {
            if (projectDir == null) {
                throw new SchemaLocationException("The GraphQL annotation processor cannot find the project directory, so it cannot"
                        + " read the SDL files from " + DEFAULT_DIR + ". Set the annotation processor option "
                        + GraphQLApiVisitor.SCHEMA_DIR_OPTION + " to the absolute path of the directory of the module's SDL files, or "
                        + CODE_FIRST_ADVICE);
            }
            return projectDir.resolve(DEFAULT_DIR);
        }
        Path dir = Paths.get(option);
        if (dir.isAbsolute()) {
            return dir;
        }
        if (projectDir == null) {
            throw new SchemaLocationException("The GraphQL annotation processor cannot find the project directory, which the"
                    + " relative path " + option + " of the annotation processor option " + GraphQLApiVisitor.SCHEMA_DIR_OPTION
                    + " is relative to. Set the option to an absolute path");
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

    /**
     * How a module defines its schema.
     */
    enum Mode {
        /**
         * With SDL files of its own.
         */
        SCHEMA_FIRST(SchemaFiles.SCHEMA_FIRST),
        /**
         * With no SDL files of its own: its resolvers bind to the types of the schemas of its
         * dependencies, or of the types that the application adds in code.
         */
        CODE_FIRST(SchemaFiles.CODE_FIRST);

        private final String value;

        Mode(String value) {
            this.value = value;
        }

        /**
         * @return the value of the option
         */
        String value() {
            return value;
        }
    }

    /**
     * Thrown when the processor cannot tell which SDL files the module, or a module it depends on, has.
     */
    static final class SchemaLocationException extends RuntimeException {

        SchemaLocationException(String message) {
            super(message);
        }
    }
}
