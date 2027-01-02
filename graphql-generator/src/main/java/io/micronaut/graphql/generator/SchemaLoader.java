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
package io.micronaut.graphql.generator;

import graphql.language.DirectiveDefinition;
import graphql.language.SDLDefinition;
import graphql.language.SourceLocation;
import graphql.parser.MultiSourceReader;
import graphql.parser.ParserOptions;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;
import graphql.schema.idl.UnExecutableSchemaGenerator;
import graphql.schema.idl.errors.SchemaProblem;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Loads a GraphQL schema from SDL files. Each file is parsed on its own so that problems point at the file,
 * line and column where they occur; the definitions of all the files are then merged (so a type can be
 * extended in another file) and the schema is built without runtime wiring, custom scalars accepting any
 * value.
 *
 * @since 6.0.0
 */
public final class SchemaLoader {

    private static final ParserOptions SDL_OPTIONS = ParserOptions.getDefaultSdlParserOptions()
        .transform(builder -> builder.captureSourceLocation(true));

    private SchemaLoader() {
    }

    /**
     * Loads a schema from SDL files and the SDL files of directories. A file that does not exist and a
     * directory without SDL files are a problem, next to other files as well: a schema that lacks the
     * definitions of a mistyped path may be valid.
     *
     * @param sources the files and directories
     * @param baseDir the directory to show paths relative to, or {@code null} for absolute paths
     * @return the result, with the schema when there are no problems
     */
    public static Result load(Collection<Path> sources, @Nullable Path baseDir) {
        List<Path> files = SourceFiles.expand(sources, SourceFiles.SCHEMA_EXTENSIONS);
        List<Problem> problems = new ArrayList<>();
        List<Path> withoutFiles = SourceFiles.withoutFiles(sources, SourceFiles.SCHEMA_EXTENSIONS);
        if (files.isEmpty() || !withoutFiles.isEmpty()) {
            problems.add(new Problem(null, 0, 0, "No GraphQL schema files found in " + withoutFiles));
        }
        if (files.isEmpty()) {
            return new Result(null, files, problems);
        }
        TypeDefinitionRegistry registry = new TypeDefinitionRegistry();
        String lastFile = null;
        for (Path file : files) {
            String name = SourceFiles.displayName(file, baseDir);
            String content = SourceFiles.read(file);
            if (content.isBlank()) {
                continue;
            }
            lastFile = name;
            try {
                TypeDefinitionRegistry fileRegistry = new SchemaParser().parse(MultiSourceReader.newMultiSourceReader()
                    .string(content, name)
                    .trackData(false)
                    .build(), SDL_OPTIONS);
                List<Problem> redefinitions = redefinitions(registry, fileRegistry);
                if (redefinitions.isEmpty()) {
                    registry.merge(fileRegistry);
                } else {
                    problems.addAll(redefinitions);
                }
            } catch (SchemaProblem e) {
                e.getErrors().forEach(error -> problems.addAll(Problem.of(error, name)));
            }
        }
        if (!problems.isEmpty()) {
            return new Result(null, files, problems);
        }
        try {
            return new Result(UnExecutableSchemaGenerator.makeUnExecutableSchema(registry), files, problems);
        } catch (SchemaProblem e) {
            String defaultFile = files.size() == 1 ? lastFile : null;
            e.getErrors().forEach(error -> problems.addAll(Problem.of(error, defaultFile)));
            return new Result(null, files, problems);
        }
    }

    /**
     * Loads a schema, failing when there are problems.
     *
     * @param sources the files and directories
     * @param baseDir the directory to show paths relative to, or {@code null} for absolute paths
     * @return the schema
     * @throws GraphQLSourceException if the schema has problems
     */
    public static GraphQLSchema loadOrFail(Collection<Path> sources, @Nullable Path baseDir) {
        Result result = load(sources, baseDir);
        GraphQLSchema schema = result.schema();
        if (schema == null) {
            throw new GraphQLSourceException("Invalid GraphQL schema:", result.problems());
        }
        return schema;
    }

    /**
     * Finds the definitions of a file that redefine a type, scalar or directive of the files read before,
     * reporting them at the location of the redefinition, which the errors of the registry do not.
     */
    private static List<Problem> redefinitions(TypeDefinitionRegistry registry, TypeDefinitionRegistry fileRegistry) {
        List<Problem> problems = new ArrayList<>();
        Map<String, SDLDefinition<?>> existing = new LinkedHashMap<>();
        registry.types().forEach(existing::put);
        registry.scalars().forEach(existing::put);
        Map<String, SDLDefinition<?>> added = new LinkedHashMap<>();
        fileRegistry.types().forEach(added::put);
        fileRegistry.scalars().forEach(added::put);
        added.forEach((name, definition) -> {
            SDLDefinition<?> previous = existing.get(name);
            if (previous != null && previous.getSourceLocation() != null && definition.getSourceLocation() != null) {
                problems.add(Problem.of(definition.getSourceLocation(), null,
                    "The type '" + name + "' is already defined at " + position(previous.getSourceLocation())));
            }
        });
        fileRegistry.getDirectiveDefinitions().forEach((name, definition) -> {
            DirectiveDefinition previous = registry.getDirectiveDefinitions().get(name);
            if (previous != null && previous.getSourceLocation() != null && definition.getSourceLocation() != null) {
                problems.add(Problem.of(definition.getSourceLocation(), null,
                    "The directive '@" + name + "' is already defined at " + position(previous.getSourceLocation())));
            }
        });
        return problems;
    }

    private static String position(SourceLocation location) {
        return location.getSourceName() + ":" + location.getLine() + ":" + location.getColumn();
    }

    /**
     * The result of loading a schema.
     *
     * @param schema   the schema, or {@code null} if there are problems
     * @param files    the SDL files that were read
     * @param problems the problems found
     */
    public record Result(@Nullable GraphQLSchema schema, List<Path> files, List<Problem> problems) {
    }
}
