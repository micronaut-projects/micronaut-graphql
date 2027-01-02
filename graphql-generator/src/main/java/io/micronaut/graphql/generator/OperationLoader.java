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

import graphql.language.Definition;
import graphql.language.Document;
import graphql.parser.InvalidSyntaxException;
import graphql.parser.MultiSourceReader;
import graphql.parser.Parser;
import graphql.parser.ParserEnvironment;
import graphql.parser.ParserOptions;
import graphql.schema.GraphQLSchema;
import graphql.validation.Validator;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * Loads client operation documents. The definitions of all the files form one document, as with other
 * GraphQL client tooling, so a fragment declared in one file can be used in another and operation names
 * must be unique across files.
 *
 * @since 6.0.0
 */
public final class OperationLoader {

    private static final ParserOptions OPERATION_OPTIONS = ParserOptions.getDefaultSdlParserOptions()
        .transform(builder -> builder.captureSourceLocation(true));

    private OperationLoader() {
    }

    /**
     * Parses operation documents and the documents of directories.
     *
     * @param sources the files and directories
     * @param baseDir the directory to show paths relative to, or {@code null} for absolute paths
     * @return the result, with the merged document when there are no syntax errors
     */
    public static Result load(Collection<Path> sources, @Nullable Path baseDir) {
        List<Path> files = SourceFiles.expand(sources, SourceFiles.OPERATION_EXTENSIONS);
        List<Problem> problems = new ArrayList<>();
        List<Definition> definitions = new ArrayList<>();
        for (Path file : files) {
            String name = SourceFiles.displayName(file, baseDir);
            String content = SourceFiles.read(file);
            if (content.isBlank()) {
                continue;
            }
            try {
                Document document = Parser.parse(ParserEnvironment.newParserEnvironment()
                    .document(MultiSourceReader.newMultiSourceReader().string(content, name).trackData(false).build())
                    .parserOptions(OPERATION_OPTIONS)
                    .locale(Locale.ENGLISH)
                    .build());
                definitions.addAll(document.getDefinitions());
            } catch (InvalidSyntaxException e) {
                problems.add(Problem.of(e.getLocation(), name, e.getMessage()));
            }
        }
        Document document = problems.isEmpty() ? Document.newDocument().definitions(definitions).build() : null;
        return new Result(document, files, problems);
    }

    /**
     * Validates operations against a schema with the validation rules of the GraphQL specification.
     *
     * @param schema   the schema
     * @param document the operations
     * @return the problems found
     */
    public static List<Problem> validate(GraphQLSchema schema, Document document) {
        if (document.getDefinitions().isEmpty()) {
            return List.of();
        }
        return new Validator().validateDocument(schema, document, Locale.ENGLISH).stream()
            .flatMap(error -> Problem.of(error, null).stream())
            .toList();
    }

    /**
     * The result of loading operations.
     *
     * @param document the definitions of all the files, or {@code null} if there are syntax errors
     * @param files    the operation files that were read
     * @param problems the syntax errors found
     */
    public record Result(@Nullable Document document, List<Path> files, List<Problem> problems) {
    }
}
