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
package io.micronaut.graphql.test;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An error of a response, as the GraphQL specification defines it.
 *
 * @param message    the message
 * @param path       the path of the field that failed, or null
 * @param locations  the locations in the document, each with a line and a column
 * @param extensions the extensions, such as the classification of the error
 * @since 6.0.0
 */
public record ResponseError(String message,
                            @Nullable List<@Nullable Object> path,
                            List<Map<String, Object>> locations,
                            Map<String, Object> extensions) {

    /**
     * Creates an immutable {@link ResponseError} with defensive copies of its collections. The
     * maps and lists nested in the extensions are copied too, so that the error is immutable
     * however deep its extensions are.
     */
    public ResponseError {
        path = path == null ? null : Collections.unmodifiableList(new ArrayList<>(path));
        if (locations == null || locations.isEmpty()) {
            locations = List.of();
        } else {
            List<Map<String, Object>> copiedLocations = new ArrayList<>(locations.size());
            for (Map<String, Object> location : locations) {
                copiedLocations.add(Collections.unmodifiableMap(new LinkedHashMap<>(location)));
            }
            locations = Collections.unmodifiableList(copiedLocations);
        }
        extensions = extensions == null || extensions.isEmpty()
            ? Map.of()
            : frozenMap(extensions);
    }

    private static Map<String, Object> frozenMap(Map<?, ?> map) {
        Map<String, Object> copy = new LinkedHashMap<>(map.size());
        map.forEach((key, value) -> copy.put(String.valueOf(key), frozen(value)));
        return Collections.unmodifiableMap(copy);
    }

    private static @Nullable Object frozen(@Nullable Object value) {
        if (value instanceof Map<?, ?> map) {
            return frozenMap(map);
        }
        if (value instanceof List<?> list) {
            List<@Nullable Object> copy = new ArrayList<>(list.size());
            for (Object element : list) {
                copy.add(frozen(element));
            }
            return Collections.unmodifiableList(copy);
        }
        return value;
    }

    /**
     * @return the {@code classification} extension, or null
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
}
