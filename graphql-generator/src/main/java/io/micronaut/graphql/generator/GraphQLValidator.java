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

import graphql.schema.GraphQLSchema;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Validates SDL files and, optionally, client operation documents against the schema they define.
 *
 * @since 6.0.0
 */
public final class GraphQLValidator {

    private GraphQLValidator() {
    }

    /**
     * Validates a schema and operations.
     *
     * @param schemaSources    the SDL files and directories
     * @param operationSources the operation files and directories, possibly empty
     * @param baseDir          the directory to show paths relative to, or {@code null} for absolute paths
     * @return the result
     */
    public static Result validate(Collection<Path> schemaSources, Collection<Path> operationSources, @Nullable Path baseDir) {
        SchemaLoader.Result schema = SchemaLoader.load(schemaSources, baseDir);
        List<Problem> problems = new ArrayList<>(schema.problems());
        List<Path> operationFiles = List.of();
        if (!operationSources.isEmpty()) {
            OperationLoader.Result operations = OperationLoader.load(operationSources, baseDir);
            operationFiles = operations.files();
            problems.addAll(operations.problems());
            GraphQLSchema graphQLSchema = schema.schema();
            if (graphQLSchema != null && operations.document() != null) {
                problems.addAll(OperationLoader.validate(graphQLSchema, operations.document()));
            }
        }
        return new Result(schema.files(), operationFiles, problems);
    }

    /**
     * Validates a schema, and operations against the schema of the API they call, which may be another one.
     * Without client schema sources, or with the same files as the schema, the operations are validated against
     * the schema; without schema files, only the operations are validated. A client schema source that has no SDL
     * file, such as a file that does not exist, is a problem.
     *
     * @param schemaSources       the SDL files and directories of the schema
     * @param clientSchemaSources the SDL files and directories of the schema the operations target, possibly empty
     * @param operationSources    the operation files and directories, possibly empty
     * @param baseDir             the directory to show paths relative to, or {@code null} for absolute paths
     * @return the result, with the files of both schemas
     */
    public static Result validate(Collection<Path> schemaSources, Collection<Path> clientSchemaSources,
                                  Collection<Path> operationSources, @Nullable Path baseDir) {
        List<Path> schemaFiles = SourceFiles.expand(schemaSources, SourceFiles.SCHEMA_EXTENSIONS);
        List<Path> clientSchemaFiles = SourceFiles.expand(clientSchemaSources, SourceFiles.SCHEMA_EXTENSIONS);
        if (clientSchemaSources.isEmpty()
            || !clientSchemaFiles.isEmpty() && Set.copyOf(clientSchemaFiles).equals(Set.copyOf(schemaFiles))
                // a client schema source without a file is reported below, unless the schema has it too
                && schemaSources.containsAll(SourceFiles.withoutFiles(clientSchemaSources, SourceFiles.SCHEMA_EXTENSIONS))) {
            return validate(schemaSources, operationSources, baseDir);
        }
        Set<Path> files = new LinkedHashSet<>();
        List<Problem> problems = new ArrayList<>();
        if (!schemaFiles.isEmpty()) {
            SchemaLoader.Result schema = SchemaLoader.load(schemaSources, baseDir);
            files.addAll(schema.files());
            problems.addAll(schema.problems());
        }
        Result client = validate(clientSchemaSources, operationSources, baseDir);
        files.addAll(client.schemaFiles());
        problems.addAll(client.problems());
        return new Result(List.copyOf(files), client.operationFiles(), problems);
    }

    /**
     * The result of a validation.
     *
     * @param schemaFiles    the SDL files that were read
     * @param operationFiles the operation files that were read
     * @param problems       the problems found
     */
    public record Result(List<Path> schemaFiles, List<Path> operationFiles, List<Problem> problems) {

        /**
         * @return whether no problem was found
         */
        public boolean isValid() {
            return problems.isEmpty();
        }

        /**
         * @return a report of the validation, listing the problems
         */
        public String toReport() {
            StringBuilder sb = new StringBuilder();
            sb.append("GraphQL validation: ")
                .append(schemaFiles.size()).append(" schema file(s), ")
                .append(operationFiles.size()).append(" operation file(s), ")
                .append(problems.size()).append(" problem(s)").append('\n');
            problems.forEach(problem -> sb.append(problem.format()).append('\n'));
            return sb.toString();
        }
    }
}
