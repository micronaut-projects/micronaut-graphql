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
package example.observability;

import io.micronaut.graphql.annotation.Batched;
import io.micronaut.graphql.annotation.Field;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.graphql.annotation.Source;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@GraphQLApi
public class BookApi {

    private static final Map<String, Author> AUTHORS = Map.of("a1", new Author("a1", "Ursula"), "a2", new Author("a2", "Iain"));

    @Query
    public List<Book> books() {
        return List.of(new Book("1", "The Dispossessed", "a1"), new Book("2", "Excession", "a2"));
    }

    @Query
    public String failing() {
        throw new IllegalStateException("broken");
    }

    @Field
    @Batched
    public Map<Book, Author> author(@Source List<Book> books) {
        return books.stream().collect(Collectors.toMap(Function.identity(), book -> AUTHORS.get(book.authorId())));
    }
}
