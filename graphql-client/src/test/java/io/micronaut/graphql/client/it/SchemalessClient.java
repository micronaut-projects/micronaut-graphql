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
package io.micronaut.graphql.client.it;

import io.micronaut.graphql.client.annotation.GraphQLClient;
import io.micronaut.graphql.client.annotation.GraphQLOperation;
import io.micronaut.graphql.client.annotation.GraphQLPath;
import reactor.core.publisher.Flux;

/**
 * A client of the test service, without its schema.
 */
@GraphQLClient(value = "/", schema = "")
public interface SchemalessClient {

    @GraphQLOperation("query ($id: ID!) { book(id: $id) { title } }")
    @GraphQLPath("book.title")
    Flux<String> title(String id);

    @GraphQLOperation("{ books { id title } }")
    Flux<BookTitle> books();

    @GraphQLOperation("subscription ($count: Int!) { burst(count: $count) }")
    Flux<Integer> burst(int count);
}
