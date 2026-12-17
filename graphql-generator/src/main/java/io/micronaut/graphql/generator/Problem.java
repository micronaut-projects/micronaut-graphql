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

import graphql.GraphQLError;
import graphql.language.SourceLocation;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * A problem found in a GraphQL source file, such as a syntax error, an invalid schema definition or an
 * operation that does not validate against the schema.
 *
 * @param file    the display path of the file, or {@code null} if the problem is not tied to a file
 * @param line    the line of the problem, starting at 1, or 0 if unknown
 * @param column  the column of the problem, starting at 1, or 0 if unknown
 * @param message the description of the problem
 * @since 6.0.0
 */
public record Problem(@Nullable String file, int line, int column, String message) {

    /**
     * Creates the problems of a GraphQL error, one per location (or one without location).
     *
     * @param error       the error
     * @param defaultFile the file to report when the location of the error does not name one
     * @return the problems
     */
    public static List<Problem> of(GraphQLError error, @Nullable String defaultFile) {
        String message = error.getMessage() == null ? error.toString() : error.getMessage();
        List<SourceLocation> locations = error.getLocations();
        if (locations == null || locations.isEmpty()) {
            return List.of(new Problem(defaultFile, 0, 0, message));
        }
        return locations.stream()
            .map(location -> of(location, defaultFile, message))
            .toList();
    }

    /**
     * Creates a problem at a source location.
     *
     * @param location    the location, possibly {@code null}
     * @param defaultFile the file to report when the location does not name one
     * @param message     the description of the problem
     * @return the problem
     */
    public static Problem of(@Nullable SourceLocation location, @Nullable String defaultFile, String message) {
        if (location == null) {
            return new Problem(defaultFile, 0, 0, message);
        }
        String file = location.getSourceName() == null ? defaultFile : location.getSourceName();
        return new Problem(file, Math.max(location.getLine(), 0), Math.max(location.getColumn(), 0), message);
    }

    /**
     * Formats the problem as {@code file:line:column: message}, the format compilers use, which IDEs and
     * terminals turn into links.
     *
     * @return the formatted problem
     */
    public String format() {
        StringBuilder sb = new StringBuilder();
        if (file != null) {
            sb.append(file);
            if (line > 0) {
                sb.append(':').append(line);
                if (column > 0) {
                    sb.append(':').append(column);
                }
            }
            sb.append(": ");
        }
        return sb.append(message).toString();
    }

    @Override
    public String toString() {
        return format();
    }
}
