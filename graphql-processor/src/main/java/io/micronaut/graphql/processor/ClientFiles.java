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

import graphql.GraphQLError;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;
import graphql.schema.idl.errors.SchemaProblem;
import graphql.schema.validation.InvalidSchemaException;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * The files of the GraphQL clients of a module: the schemas of the services, and the documents
 * that the methods of the clients name, in the directory of the GraphQL client files.
 *
 * @since 6.0.0
 */
final class ClientFiles {

    private static final String DEFAULT_DIR = "src/main/resources/graphql-client";
    private static final List<String> SCHEMA_EXTENSIONS = List.of(".graphqls", ".gqls");
    private static final List<String> DOCUMENT_EXTENSIONS = List.of(".graphql", ".gql");

    private final VisitorContext context;
    private final Map<Path, Schema> schemas = new HashMap<>();

    ClientFiles(VisitorContext context) {
        this.context = context;
    }

    /**
     * @return the directory of the GraphQL client files, or null if the compiler gives no project
     * directory and no option names one
     */
    @Nullable Path directory() {
        // javac reads only the options passed to it, not a system property of the build that
        // another compilation of the same JVM may have set
        String option = ProcessorOptions.get(context, GraphQLClientVisitor.CLIENT_DIR_OPTION);
        if (option != null && Paths.get(option).isAbsolute()) {
            return Paths.get(option);
        }
        Path projectDir = context.getProjectDir().orElse(null);
        if (option == null) {
            return projectDir == null ? null : projectDir.resolve(DEFAULT_DIR);
        }
        Path dir = Paths.get(option);
        return projectDir == null ? dir.toAbsolutePath() : projectDir.resolve(dir);
    }

    /**
     * @param directory the directory of the GraphQL client files
     * @return the directory that the files that a client names must be in: the project directory if
     * the one of the client files is in it, and that one otherwise
     */
    private Path boundary(Path directory) {
        Path root = directory.toAbsolutePath().normalize();
        Path projectDir = context.getProjectDir().orElse(null);
        if (projectDir != null) {
            // the compiler may give the project directory with its symbolic links followed, and the
            // build the directory of the client files without
            for (Path parent = root; parent != null; parent = parent.getParent()) {
                if (isSame(parent, projectDir)) {
                    return parent;
                }
            }
        }
        return root;
    }

    private static boolean isSame(Path directory, Path other) {
        try {
            return Files.isSameFile(directory, other);
        } catch (IOException e) {
            // one of them does not exist
            return false;
        }
    }

    /**
     * @param directory the directory of the GraphQL client files
     * @param name      the schema that a client names
     * @return the file or directory of the schema, which may not exist
     * @throws IllegalArgumentException if the client may not name it
     */
    Path schema(Path directory, String name) {
        Path boundary = boundary(directory);
        Path path = directory.toAbsolutePath().normalize().resolve(name).normalize();
        if (!path.startsWith(boundary)) {
            throw new IllegalArgumentException("The GraphQL client schema path escapes " + boundary + ": " + name);
        }
        return path;
    }

    /**
     * @param directory the directory of the GraphQL client files
     * @param name      the name of a document, without its extension
     * @return the document file, or null if there is none
     * @throws IllegalArgumentException if a client may not name it
     */
    @Nullable Path document(Path directory, String name) {
        Path root = directory.toAbsolutePath().normalize();
        Path boundary = boundary(directory);
        for (String extension : DOCUMENT_EXTENSIONS) {
            Path file = root.resolve(name + extension).normalize();
            if (!file.startsWith(boundary)) {
                throw new IllegalArgumentException("The GraphQL client document path escapes " + boundary + ": " + name);
            }
            if (Files.isRegularFile(file)) {
                return file;
            }
        }
        return null;
    }

    static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to read " + file, e);
        }
    }

    /**
     * Reads, once, a schema file, or the schema files of a directory.
     *
     * @param path the file or directory
     * @return the schema, or the problem that it has
     */
    Schema schema(Path path) {
        return schemas.computeIfAbsent(path.toAbsolutePath().normalize(), ClientFiles::load);
    }

    private static Schema load(Path path) {
        List<Path> files = new ArrayList<>();
        if (Files.isDirectory(path)) {
            try (Stream<Path> paths = Files.walk(path)) {
                paths.filter(Files::isRegularFile)
                    .filter(file -> SCHEMA_EXTENSIONS.stream().anyMatch(extension -> file.getFileName().toString().endsWith(extension)))
                    .sorted()
                    .forEach(files::add);
            } catch (IOException e) {
                return Schema.invalid("Unable to read the schema files of " + path + ": " + e.getMessage());
            }
            if (files.isEmpty()) {
                return Schema.invalid("The directory " + path + " has no GraphQL schema files");
            }
        } else if (Files.isRegularFile(path)) {
            files.add(path);
        } else {
            return Schema.MISSING;
        }
        TypeDefinitionRegistry registry = new TypeDefinitionRegistry();
        SchemaParser parser = new SchemaParser();
        List<String> hashes = new ArrayList<>(files.size());
        for (Path file : files) {
            String content = read(file);
            hashes.add(ModuleWriter.sha256(content));
            try {
                registry.merge(parser.parse(content));
            } catch (SchemaProblem e) {
                return invalid("file " + file, messages(e.getErrors()));
            }
        }
        try {
            GraphQLSchema schema = new SchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.MOCKED_WIRING);
            // whatever the names of the files, whose definitions make the schema
            Collections.sort(hashes);
            return new Schema(schema, ModuleWriter.sha256(String.join("\n", hashes)), null);
        } catch (SchemaProblem e) {
            return invalid(path.toString(), messages(e.getErrors()));
        } catch (InvalidSchemaException e) {
            return invalid(path.toString(), e.getMessage());
        }
    }

    private static Schema invalid(String source, @Nullable String problem) {
        return Schema.invalid("The GraphQL schema " + source + " is invalid: " + problem);
    }

    private static String messages(List<GraphQLError> errors) {
        List<String> messages = new ArrayList<>(errors.size());
        for (GraphQLError error : errors) {
            messages.add(error.getMessage());
        }
        return String.join("; ", messages);
    }

    /**
     * A schema, or why there is none.
     *
     * @param schema  the schema, or null
     * @param sha256  the digest of the digests of the schema files, or null if there is no schema
     * @param problem what is wrong with the schema files, or null if there are none
     */
    record Schema(@Nullable GraphQLSchema schema, @Nullable String sha256, @Nullable String problem) {

        /**
         * The schema of a path with no file.
         */
        private static final Schema MISSING = new Schema(null, null, null);

        private static Schema invalid(String problem) {
            return new Schema(null, null, problem);
        }
    }
}
