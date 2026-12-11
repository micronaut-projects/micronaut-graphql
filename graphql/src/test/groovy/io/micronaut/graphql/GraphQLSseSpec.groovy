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
package io.micronaut.graphql

import graphql.GraphQL
import graphql.schema.DataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.json.JsonMapper
import io.micronaut.runtime.server.EmbeddedServer
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.time.Duration

class GraphQLSseSpec extends Specification {

    @AutoCleanup
    EmbeddedServer embeddedServer

    @AutoCleanup
    HttpClient httpClient

    void "a subscription streams a next event for each result, then a complete event"() {
        given:
        start([:])

        when:
        HttpResponse<String> response = stream([query: "subscription { ticks }"])

        then:
        response.status.code == 200
        response.contentType.get().name == "text/event-stream"
        response.header(HttpHeaders.CACHE_CONTROL) == "no-cache"
        events(response.body()) == [
                [event: "next", data: [data: [ticks: 1]]],
                [event: "next", data: [data: [ticks: 2]]],
                [event: "next", data: [data: [ticks: 3]]],
                [event: "complete", data: null],
        ]
    }

    void "a query and a mutation stream one result each"() {
        given:
        start([:])

        expect:
        events(stream([query: "{ hello }"]).body()) == [[event: "next", data: [data: [hello: "world"]]], [event: "complete", data: null]]
        events(stream([query: "mutation { touch }"]).body()) == [[event: "next", data: [data: [touch: true]]], [event: "complete", data: null]]
    }

    void "a source that fails ends the stream with a masked error and a complete event"() {
        given:
        start([:])

        when:
        List<Map> events = events(stream([query: "subscription { failing }"]).body())

        then:
        events.size() == 2
        events[0].event == "next"
        events[0].data == [errors: [[message: "Internal server error"]]]
        events[1].event == "complete"
    }

    void "a request that cannot be executed is answered with a status, not a stream"() {
        when:
        start([:])
        stream([query: "subscription { missing }"])

        then:
        HttpClientResponseException e = thrown()
        e.status.code == 422
        e.response.contentType.get().name == GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON
        e.response.getBody(String).get().contains("FieldUndefined")
    }

    void "a malformed body is a bad request"() {
        when:
        start([:])
        httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", "{")
                .contentType("application/json").accept("text/event-stream"), String)

        then:
        HttpClientResponseException e = thrown()
        e.status.code == 400
    }

    void "a stream sends keep-alive comments while it waits"() {
        given:
        start(["graphql.http.sse.keep-alive": "50ms"])

        when:
        String body = stream([query: "subscription { slow }"]).body()

        then:
        body.contains(":keep-alive") || body.contains(": keep-alive")
        events(body).last() == [event: "complete", data: null]
    }

    void "only a client that names text/event-stream and prefers it gets a stream: #accept"() {
        given:
        start([:])

        when:
        HttpResponse<String> response = httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", [query: "{ hello }"]).accept(accept), String)

        then:
        response.contentType.get().name == expected

        where:
        accept                                         | expected
        "*/*"                                          | GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON
        "application/json, text/event-stream;q=0.5"    | "application/json"
        "text/event-stream, application/json"          | "text/event-stream"
        "text/event-stream"                            | "text/event-stream"
    }

    void "event streams can be turned off"() {
        when:
        start(["graphql.http.sse.enabled": false])
        stream([query: "{ hello }"])

        then:
        HttpClientResponseException e = thrown()
        e.status.code == 406
    }

    void "a subscription over an ordinary POST is still refused"() {
        when:
        start([:])
        httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", [query: "subscription { ticks }"])
                .accept(GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON), String)

        then:
        HttpClientResponseException e = thrown()
        e.status.code == 422
        e.response.getBody(String).get().contains("subscription")
    }

    private void start(Map<String, Object> properties) {
        embeddedServer = ApplicationContext.run(EmbeddedServer, ["spec.name": "GraphQLSseSpec"] + properties)
        httpClient = embeddedServer.applicationContext.createBean(HttpClient, embeddedServer.URL)
    }

    private HttpResponse<String> stream(Map body) {
        httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", body).accept("text/event-stream"), String)
    }

    private List<Map> events(String body) {
        JsonMapper mapper = embeddedServer.applicationContext.getBean(JsonMapper)
        body.split(/\r?\n\r?\n/).findAll { block -> block.readLines().any { it.startsWith("event:") } }.collect { String block ->
            Map<String, String> fields = [:]
            block.readLines().each { String line ->
                int colon = line.indexOf(':')
                if (colon > 0) {
                    fields[line.substring(0, colon)] = line.substring(colon + 1).trim()
                }
            }
            String data = fields.data
            [event: fields.event, data: data ? mapper.readValue(data, Map) : null]
        }
    }

    @Factory
    @Requires(property = "spec.name", value = "GraphQLSseSpec")
    static class SchemaFactory {

        @Bean
        GraphQL graphQL() {
            def registry = new SchemaParser().parse('''
                type Query { hello: String }
                type Mutation { touch: Boolean }
                type Subscription { ticks: Int, failing: Int, slow: Int }
                ''')
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query").dataFetcher("hello", { "world" } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Mutation").dataFetcher("touch", { true } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Subscription")
                            .dataFetcher("ticks", { Flux.just(1, 2, 3) } as DataFetcher)
                            .dataFetcher("failing", { Flux.error(new IllegalStateException("boom")) } as DataFetcher)
                            .dataFetcher("slow", { Flux.just(1).delayElements(Duration.ofMillis(300)) } as DataFetcher))
                    .build()
            GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }
}
