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

import org.jspecify.annotations.Nullable;

/**
 * A change between a baseline schema and the current schema.
 *
 * @param severity the severity of the change for clients
 * @param category the kind of change, such as {@code MISSING}, {@code STRICTER}, {@code INVALID} or
 *                 {@code ADDITION}
 * @param typeName the name of the type that changed
 * @param member   the field, argument or value of the type that changed, or {@code null}
 * @param message  the description of the change
 * @since 6.0.0
 */
public record SchemaChange(ChangeSeverity severity, String category, String typeName, @Nullable String member, String message) {

    /**
     * @return the coordinate of the change: {@code Type} or {@code Type.member}
     */
    public String coordinate() {
        return member == null ? typeName : typeName + "." + member;
    }
}
