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
package example.micronaut;

import graphql.GraphqlErrorException;
import io.micronaut.graphql.GraphQLErrorType;
import io.micronaut.graphql.pagination.Connection;
import io.micronaut.graphql.pagination.Edge;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Pages of books, whose cursors are their indexes, for both the annotated API and the data
 * fetchers of the schema-first factory.
 */
final class BookPages {

    private BookPages() {
    }

    static Connection<Book> page(List<Book> all, @Nullable Integer first, @Nullable String after) {
        if (first != null && first < 0) {
            throw invalid("first must not be negative");
        }
        int start = after == null ? 0 : (int) Math.min((long) index(after) + 1, all.size());
        int remaining = all.size() - start;
        int limit = first == null ? remaining : Math.min(first, remaining);
        List<Edge<Book>> edges = new ArrayList<>(limit);
        for (int i = start; i < start + limit; i++) {
            edges.add(new Edge<>(all.get(i), String.valueOf(i)));
        }
        return Connection.of(edges, start + limit < all.size(), start > 0);
    }

    /**
     * @param cursor a cursor of the connection
     * @return the index of its book
     */
    private static int index(String cursor) {
        if (cursor.isEmpty() || cursor.length() > 10 || !cursor.chars().allMatch(c -> c >= '0' && c <= '9')) {
            throw invalid("after is not a cursor of the connection");
        }
        long index = Long.parseLong(cursor);
        if (index > Integer.MAX_VALUE) {
            throw invalid("after is not a cursor of the connection");
        }
        return (int) index;
    }

    private static GraphqlErrorException invalid(String message) {
        return GraphqlErrorException.newErrorException().message(message).errorClassification(GraphQLErrorType.BAD_REQUEST).build();
    }
}
