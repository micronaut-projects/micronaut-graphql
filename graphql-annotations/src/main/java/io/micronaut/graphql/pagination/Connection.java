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
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * A page of a list, as the
 * <a href="https://relay.dev/graphql/connections.htm">GraphQL Cursor Connections specification</a>
 * defines it. In a code-first schema, a resolver that returns {@code Connection<Book>} gets the
 * types {@code BookConnection}, {@code BookEdge} and {@code PageInfo}.
 *
 * <p>{@link DataConnections} builds a connection from a Micronaut Data page.</p>
 *
 * @param edges    the items of the page, each with its cursor
 * @param pageInfo whether there are more items, and the cursors of the first and last edges
 * @param <T>      the type of the items
 * @since 6.0.0
 */
// for KSP, which does not see that a compiled class is a record, and so not its properties
@AccessorsStyle(readPrefixes = "")
@Introspected
@GraphQLAccessChecked
public record Connection<T>(List<Edge<T>> edges, PageInfo pageInfo) {

    /**
     * @param edges    the items of the page, each with its cursor
     * @param pageInfo whether there are more items
     */
    public Connection {
        edges = List.copyOf(edges);
        Objects.requireNonNull(pageInfo, "pageInfo");
    }

    /**
     * Builds a connection from the items of a page.
     *
     * @param nodes           the items, in order
     * @param cursor          gives the cursor of an item
     * @param hasNextPage     whether there are items after the last one
     * @param hasPreviousPage whether there are items before the first one
     * @param <T>             the type of the items
     * @return the connection
     */
    public static <T> Connection<T> of(List<T> nodes, Function<? super T, String> cursor, boolean hasNextPage, boolean hasPreviousPage) {
        List<Edge<T>> edges = new ArrayList<>(nodes.size());
        for (T node : nodes) {
            edges.add(new Edge<>(node, cursor.apply(node)));
        }
        return of(edges, hasNextPage, hasPreviousPage);
    }

    /**
     * Builds a connection from edges.
     *
     * @param edges           the edges, in order
     * @param hasNextPage     whether there are items after the last edge
     * @param hasPreviousPage whether there are items before the first edge
     * @param <T>             the type of the items
     * @return the connection
     */
    public static <T> Connection<T> of(List<Edge<T>> edges, boolean hasNextPage, boolean hasPreviousPage) {
        @Nullable String start = edges.isEmpty() ? null : edges.get(0).cursor();
        @Nullable String end = edges.isEmpty() ? null : edges.get(edges.size() - 1).cursor();
        return new Connection<>(edges, new PageInfo(hasNextPage, hasPreviousPage, start, end));
    }

    /**
     * @param <T> the type of the items
     * @return a connection with no items
     */
    public static <T> Connection<T> empty() {
        return of(List.<Edge<T>>of(), false, false);
    }
}
