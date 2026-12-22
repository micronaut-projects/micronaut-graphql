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
package io.micronaut.graphql.generator.client;

import org.jspecify.annotations.Nullable;

import java.util.Locale;

/**
 * Controls which nullability annotations the client generator emits on generated Java sources.
 *
 * @since 6.0.0
 */
public enum NullabilityMode {

    /**
     * Emits a {@code @NullMarked} {@code package-info.java} and JSpecify
     * {@code @org.jspecify.annotations.Nullable} type-use annotations on nullable positions.
     */
    JSPECIFY,

    /**
     * Emits no nullability annotations and no {@code package-info.java}.
     */
    NONE;

    /**
     * Parses a nullability mode name case-insensitively, defaulting {@code null} or blank values to
     * {@link #JSPECIFY}.
     *
     * @param value the mode name, or {@code null}
     * @return the parsed {@link NullabilityMode}
     * @throws IllegalArgumentException if the value is not a recognized mode
     */
    public static NullabilityMode parse(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return JSPECIFY;
        }
        String normalized = value.strip().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "JSPECIFY" -> JSPECIFY;
            case "NONE" -> NONE;
            default -> throw new IllegalArgumentException(
                "Invalid GraphQL client nullability mode '" + value + "'. Expected one of: JSPECIFY, NONE");
        };
    }
}
