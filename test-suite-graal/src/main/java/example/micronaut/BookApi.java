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

import io.micronaut.context.annotation.Requires;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.GraphQLId;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.graphql.pagination.Connection;
import io.micronaut.graphql.pagination.Edge;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

@GraphQLApi
@Requires(property = "graal.api.mode", value = "codefirst")
public class BookApi {

    private final DbRepository repository;

    public BookApi(DbRepository repository) {
        this.repository = repository;
    }

    @Query
    public @Nullable Book bookById(@Nullable @GraphQLId String id) {
        return repository.findAllBooks().stream()
            .filter(book -> book.id().equals(id))
            .findFirst()
            .orElse(null);
    }

    @Query
    public Connection<Book> bookPage(@Nullable Integer first, @Nullable String after) {
        List<Book> all = repository.findAllBooks();
        int start = after == null ? 0 : Integer.parseInt(after) + 1;
        int limit = first == null ? all.size() : Math.min(first, all.size() - start);
        List<Edge<Book>> edges = new ArrayList<>(Math.max(0, limit));
        for (int i = start; i < start + limit; i++) {
            edges.add(new Edge<>(all.get(i), String.valueOf(i)));
        }
        return Connection.of(edges, start + limit < all.size(), start > 0);
    }
}
