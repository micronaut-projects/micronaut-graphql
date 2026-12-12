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
package io.micronaut.graphql.test;

import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.graphql.client.transport.GraphQLClientRequest;
import io.micronaut.graphql.client.transport.HttpGraphQLClientTransport;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.json.JsonMapper;
import org.reactivestreams.Publisher;

import java.util.Map;
import java.util.concurrent.CompletionStage;

/**
 * Sends requests over HTTP, as the GraphQL over HTTP specification defines: a query or a mutation
 * with a JSON {@code POST}, and a subscription with a {@code POST} whose response is a stream of
 * server-sent events, which needs {@code graphql.http.sse.enabled}.
 *
 * <pre>{@code
 * GraphQLTester tester = GraphQLTester.create(new HttpGraphQLTransport(client, "/graphql", jsonMapper), jsonMapper);
 * }</pre>
 *
 * <p>A response with an error status whose body is a GraphQL response, such as that of a document
 * that does not validate, is given as that response, with its errors. Any other response with an
 * error status, such as a {@code 404} of a path that is not the GraphQL endpoint, fails the
 * request.</p>
 *
 * <p>The requests are sent by the HTTP transport of the declarative GraphQL client,
 * {@code micronaut-graphql-client}.</p>
 *
 * @since 6.0.0
 */
public final class HttpGraphQLTransport implements GraphQLTransport {

    private final HttpGraphQLClientTransport transport;
    private final JsonMapper jsonMapper;

    /**
     * @param client     the client, such as one injected with {@code @Client("/")}
     * @param path       the path of the GraphQL endpoint, such as {@code /graphql}
     * @param jsonMapper writes the requests and reads the events of subscriptions
     */
    public HttpGraphQLTransport(HttpClient client, String path, JsonMapper jsonMapper) {
        this.transport = new HttpGraphQLClientTransport(client, path, jsonMapper);
        this.jsonMapper = jsonMapper;
    }

    @Override
    public CompletionStage<Map<String, Object>> execute(GraphQLRequest request) {
        return transport.execute(request(request))
            .map(response -> HttpGraphQLClientTransport.toMap(jsonMapper, response))
            .onErrorMap(HttpClientResponseException.class, HttpGraphQLTransport::notGraphQL)
            .toFuture();
    }

    @Override
    public Publisher<Map<String, Object>> executeSubscription(GraphQLRequest request) {
        return transport.executeSubscription(request(request))
            .map(response -> HttpGraphQLClientTransport.toMap(jsonMapper, response))
            .onErrorMap(HttpClientResponseException.class, HttpGraphQLTransport::notGraphQL);
    }

    /**
     * @return the failure of a response that is not a GraphQL response
     */
    private static IllegalStateException notGraphQL(HttpClientResponseException e) {
        return new IllegalStateException(e.getMessage(), e);
    }

    private static GraphQLClientRequest request(GraphQLRequest request) {
        return new GraphQLClientRequest(request.getDocument(), request.getOperationName(), request.getVariables(),
            request.getExtensions());
    }
}
