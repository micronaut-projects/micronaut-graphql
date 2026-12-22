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
package io.micronaut.graphql.client;

import io.micronaut.core.annotation.Introspected;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An error of a GraphQL response.
 *
 * @param message    the message
 * @param locations  the locations in the document that the error is about
 * @param path       the path of the field the error is about, as response keys and list
 *                   indexes, or null
 * @param extensions the extensions of the error
 * @since 6.0.0
 */
@Introspected
public record GraphQLResponseError(String message,
                                   List<Location> locations,
                                   @Nullable List<Object> path,
                                   Map<String, Object> extensions) {

    /**
     * @param message    the message
     * @param locations  the locations
     * @param path       the path
     * @param extensions the extensions
     */
    public GraphQLResponseError {
        locations = List.copyOf(locations);
        // a path may hold neither nulls nor anything but names and indexes
        path = path == null ? null : Collections.unmodifiableList(new ArrayList<>(path));
        extensions = Collections.unmodifiableMap(new LinkedHashMap<>(extensions));
    }

    /**
     * @return the {@code classification} extension, such as {@code ValidationError}, or null
     */
    public @Nullable String classification() {
        Object classification = extensions.get("classification");
        return classification == null ? null : String.valueOf(classification);
    }

    /**
     * @return the path as a string such as {@code books[0].author}, or an empty string
     */
    public String pathString() {
        if (path == null) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (Object segment : path) {
            if (segment instanceof Number) {
                builder.append('[').append(segment).append(']');
            } else {
                if (!builder.isEmpty()) {
                    builder.append('.');
                }
                builder.append(segment);
            }
        }
        return builder.toString();
    }

    @Override
    public String toString() {
        return path == null ? message : message + " (at " + pathString() + ")";
    }

    /**
     * A location in a GraphQL document.
     *
     * @param line   the line, from 1
     * @param column the column, from 1
     */
    @Introspected
    public record Location(int line, int column) {
    }
}
