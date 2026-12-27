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
package io.micronaut.graphql.pagination;

import io.micronaut.core.annotation.AccessorsStyle;
import io.micronaut.core.annotation.Introspected;
import io.micronaut.graphql.annotation.GraphQLAccessChecked;

import java.util.Objects;

/**
 * An item of a {@link Connection} and its cursor.
 *
 * @param node   the item
 * @param cursor the opaque position of the item, which a client passes back to page from it
 * @param <T>    the type of the item
 * @since 6.0.0
 */
// for KSP, which does not see that a compiled class is a record, and so not its properties
@AccessorsStyle(readPrefixes = "")
@Introspected
@GraphQLAccessChecked
public record Edge<T>(T node, String cursor) {

    /**
     * @param node   the item
     * @param cursor the position of the item
     */
    public Edge {
        Objects.requireNonNull(node, "node");
        Objects.requireNonNull(cursor, "cursor");
    }
}
