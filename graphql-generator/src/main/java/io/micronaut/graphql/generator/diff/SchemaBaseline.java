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
package io.micronaut.graphql.generator.diff;

import graphql.schema.GraphQLSchema;
import graphql.schema.idl.SchemaPrinter;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Prints the baseline of a schema: the SDL of the merged schema with its types sorted by name, so that the
 * baseline does not depend on how the schema is split into files and its diffs stay readable.
 *
 * @since 6.0.0
 */
public final class SchemaBaseline {

    private static final SchemaPrinter PRINTER = new SchemaPrinter(SchemaPrinter.Options.defaultOptions()
        .includeScalarTypes(true)
        .includeSchemaDefinition(false)
        .includeIntrospectionTypes(false)
        .includeDirectiveDefinitions(true));

    private SchemaBaseline() {
    }

    /**
     * Prints a schema as baseline SDL.
     *
     * @param schema the schema
     * @return the SDL
     */
    public static String print(GraphQLSchema schema) {
        return PRINTER.print(schema);
    }

    /**
     * Writes the baseline of a schema to a file, creating its directory.
     *
     * @param schema the schema
     * @param file   the baseline file
     */
    public static void write(GraphQLSchema schema, Path file) {
        try {
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(file, print(schema));
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to write the schema baseline " + file + ": " + e.getMessage(), e);
        }
    }
}
