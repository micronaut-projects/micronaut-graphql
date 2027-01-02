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
import reactor.core.publisher.Flux;

import java.util.List;

/**
 * A client whose operations the {@link AttributeFilter} tells apart.
 */
@GraphQLClient(value = "attributes", subscriptionTransport = GraphQLClient.SubscriptionTransport.SSE)
public interface AttributeClient {

    @GraphQLOperation("query Titles { books { id title } }")
    List<BookTitle> books();

    @GraphQLOperation(value = "query TitlesByGet { books { id title } }", useGet = true)
    List<BookTitle> booksByGet();

    @GraphQLOperation("{ books { id title } }")
    List<BookTitle> anonymous();

    @GraphQLOperation("mutation AddBook { addBook(input: {title: \"Matter\", pages: 593, genre: FICTION}) { id title } }")
    BookTitle addBook();

    @GraphQLOperation("subscription Ticks { ticks(count: 1) }")
    Flux<Integer> ticks();
}
