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
package io.micronaut.graphql.client.test;

import io.micronaut.graphql.client.GraphQLResponse;
import io.micronaut.graphql.client.annotation.GraphQLClient;
import io.micronaut.graphql.client.annotation.GraphQLOperation;
import org.jspecify.annotations.Nullable;
import reactor.core.publisher.Flux;

@GraphQLClient(value = "stub", schema = "")
interface BookClient {

    @GraphQLOperation("query Book($id: ID!) { book(id: $id) { id title } }")
    @Nullable Book book(String id);

    @GraphQLOperation("query Book($id: ID!) { book(id: $id) { id title } }")
    GraphQLResponse<Book> bookResponse(String id);

    @GraphQLOperation(value = "query Find($title: String, $genre: String) { find(title: $title, genre: $genre) { id title } }",
        useGet = true)
    @Nullable Book find(String title, @Nullable String genre);

    @GraphQLOperation(value = "query One { one } query Two { two }", operationName = "Two")
    String two();

    @GraphQLOperation("{ anonymous }")
    @Nullable String anonymous();

    @GraphQLClient(value = "stub", schema = "", subscriptionTransport = GraphQLClient.SubscriptionTransport.SSE)
    interface Sse {

        @GraphQLOperation("subscription Ticks($count: Int!) { ticks(count: $count) }")
        Flux<Integer> ticks(int count);
    }

    @GraphQLClient(value = "stub", schema = "")
    interface OverWebSocket {

        @GraphQLOperation("subscription Ticks($count: Int!) { ticks(count: $count) }")
        Flux<Integer> ticks(int count);
    }
}
