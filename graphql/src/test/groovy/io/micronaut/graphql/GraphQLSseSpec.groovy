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

import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.execution.SubscriptionExecutionStrategy
import graphql.schema.DataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Primary
import io.micronaut.context.annotation.Replaces
import io.micronaut.context.annotation.Requires
import io.micronaut.core.async.publisher.Publishers
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.StreamingHttpClient
import io.micronaut.http.client.exceptions.HttpClientException
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.server.HttpServerConfiguration
import io.micronaut.json.JsonMapper
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class GraphQLSseSpec extends Specification {

    static volatile CountDownLatch OPEN_CANCELLED = new CountDownLatch(1)
    static volatile CountDownLatch SILENT_SUBSCRIBED = new CountDownLatch(1)
    static volatile CountDownLatch SILENT_CANCELLED = new CountDownLatch(1)
    // the results of the field "late" of the events, by the id of the event, and whether each was asked for
    static volatile Map<Integer, CompletableFuture<Integer>> LATE = [:]
    static volatile CountDownLatch LATE_FETCHED = new CountDownLatch(0)
    static final Queue<String> DECODED = new ConcurrentLinkedQueue<>()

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

    void "a complete event has an empty data field, so that a client dispatches it"() {
        given:
        start([:])

        when:
        String body = stream([query: "{ hello }"]).body()

        then:
        body.endsWith("event: complete\ndata:\n\n")
        dispatched(body)*.type == ["next", "complete"]
        dispatched(body).last().data == ""
    }

    void "each result is sent as it is produced, and a client that goes away cancels the source"() {
        given:
        start([:])
        OPEN_CANCELLED = new CountDownLatch(1)
        StreamingHttpClient streaming = embeddedServer.applicationContext.createBean(StreamingHttpClient, embeddedServer.URL)
        StringBuffer received = new StringBuffer()
        CountDownLatch firstEvent = new CountDownLatch(1)

        when: "the source emits once, then stays open"
        def subscription = Flux.from(streaming.dataStream(HttpRequest.POST("/graphql", [query: "subscription { open }"])
                .accept("text/event-stream")))
                .subscribe { buffer ->
                    received.append(buffer.toString(java.nio.charset.StandardCharsets.UTF_8))
                    if (received.toString().contains("{\"open\":1}")) {
                        firstEvent.countDown()
                    }
                }

        then: "the first result arrives before the source ends"
        firstEvent.await(10, TimeUnit.SECONDS)
        received.toString().contains('data: {"data":{"open":1}}')
        OPEN_CANCELLED.count == 1

        when: "the client disconnects"
        subscription.dispose()
        streaming.close()

        then:
        OPEN_CANCELLED.await(10, TimeUnit.SECONDS)
    }

    void "a client that goes away before the first event cancels the source, with a keep-alive of #keepAlive"() {
        given:
        start(["graphql.http.sse.keep-alive": keepAlive])
        SILENT_SUBSCRIBED = new CountDownLatch(1)
        SILENT_CANCELLED = new CountDownLatch(1)
        byte[] body = '{"query":"subscription { silent }"}'.bytes
        Socket client = new Socket(embeddedServer.host, embeddedServer.port)
        client.soTimeout = 10_000

        when:
        client.outputStream.write(("POST /graphql HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/json\r\n"
                + "Accept: text/event-stream\r\nContent-Length: ${body.length}\r\n\r\n").bytes)
        client.outputStream.write(body)

        then: "the response starts before there is an event, with a comment, which a client does not dispatch"
        SILENT_SUBSCRIBED.await(10, TimeUnit.SECONDS)
        StringBuilder received = new StringBuilder()
        while (!received.toString().contains("keep-alive\n\n")) {
            int next = client.inputStream.read()
            assert next != -1: "the server closed the connection after: " + received
            received.append((char) next)
        }
        received.toString().startsWith("HTTP/1.1 200")
        !received.toString().contains("data:")
        SILENT_CANCELLED.count == 1

        when:
        client.close()

        then:
        SILENT_CANCELLED.await(5, TimeUnit.SECONDS)

        cleanup:
        client.close()

        where:
        keepAlive << ["30s", "0s"]
    }

    void "the events of a subscription arrive in the order of its source, unless the application turns that off: #ordered"() {
        given:
        start([:])
        LATE = [1, 2, 3].collectEntries { [it, new CompletableFuture<Integer>()] }
        LATE_FETCHED = new CountDownLatch(3)

        when:
        def response = CompletableFuture.supplyAsync {
            httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", [query: "subscription { events { id late } }"])
                    .header("X-Ordered", ordered).accept("text/event-stream"), String).body()
        }

        then:
        LATE_FETCHED.await(10, TimeUnit.SECONDS)

        when: "the first event completes last"
        [2, 3, 1].each { LATE[it].complete(it) }
        String body = response.get(10, TimeUnit.SECONDS)

        then:
        events(body).findAll { it.event == "next" }.collect { it.data.data.events.id } == ids

        where:
        ordered   | ids
        "default" | [1, 2, 3]
        "true"    | [1, 2, 3]
        "false"   | [2, 3, 1]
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
        events[0].data.keySet() == ["errors"] as Set
        events[0].data.errors*.message == ["Internal server error"]
        events[1].event == "complete"
    }

    void "a source that fails ends the stream with the configured error message"() {
        given:
        start(["graphql.execution.errors.default-message": "Stream broke (configured)"])

        when:
        List<Map> events = events(stream([query: "subscription { failing }"]).body())

        then:
        events[0].event == "next"
        events[0].data.errors*.message == ["Stream broke (configured)"]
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
        body.contains(": keep-alive\n\n")
        // comments are not dispatched
        dispatched(body)*.type == ["next", "complete"]
        events(body).last() == [event: "complete", data: null]
    }

    void "a quiet stream is sent a comment every #keepAlive with the properties #configured, well within the idle timeout of the server"() {
        when:
        start(configured)

        then:
        embeddedServer.applicationContext.getBean(GraphQLHttpConfiguration).sse.keepAlive == keepAlive
        embeddedServer.applicationContext.getBean(HttpServerConfiguration).idleTimeout >= Duration.ofSeconds(30).multipliedBy(2)

        where:
        configured                             | keepAlive
        [:]                                    | Duration.ofSeconds(30)
        ["graphql.http.sse.keep-alive": "10s"] | Duration.ofSeconds(10)
        ["graphql.http.sse.keep-alive": "0s"]  | Duration.ZERO
    }

    void "the server closes a stream that is quiet for its idle timeout"() {
        given:
        start(["micronaut.server.idle-timeout": "1s", "graphql.http.sse.keep-alive": "0s"])

        when:
        stream([query: "subscription { quiet }"])

        then:
        thrown(HttpClientException)
    }

    void "keep-alive comments keep a stream that is quiet for the idle timeout of the server open"() {
        given:
        start(["micronaut.server.idle-timeout": "1s", "graphql.http.sse.keep-alive": "100ms"])

        when:
        String body = stream([query: "subscription { quiet }"]).body()

        then:
        dispatched(body)*.type == ["next", "complete"]
    }

    void "only a client that names text/event-stream and prefers it gets a stream for a query: #accept"() {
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
        "text/event-stream, application/json"          | "application/json"
        "application/graphql-response+json, application/json, text/event-stream" | GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON
        "text/event-stream;q=0.9, application/json;q=0.9" | "application/json"
        "text/event-stream, application/json;q=0.9"    | "text/event-stream"
        "text/event-stream"                            | "text/event-stream"
        "text/event-stream;q=1, application/json;q=0.8, text/event-stream;q=0.2" | "text/event-stream"
        "text/event-stream;q=0.2, application/json;q=0.8, text/event-stream;q=1" | "text/event-stream"
        // the events are written in UTF-8, and the range with the most parameters decides
        "text/event-stream;charset=utf-8, application/json;q=0.5" | "text/event-stream"
        "text/event-stream;charset=utf-16, application/json;q=0.5" | "application/json"
        "text/event-stream, application/json;q=0.5, text/event-stream;charset=utf-8;q=0.2" | "application/json"
    }

    void "a client that accepts text/event-stream as much as JSON gets a stream for a subscription: #description"() {
        given:
        start([:])

        when:
        HttpResponse<String> response = httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", body)
                .accept("application/graphql-response+json, application/json, text/event-stream"), String)

        then:
        response.contentType.get().name == "text/event-stream"
        events(response.body()).last() == [event: "complete", data: null]

        where:
        description             | body
        "its only operation"    | [query: "subscription { ticks }"]
        "the operation it names" | [query: "query Q { hello } subscription S { ticks }", operationName: "S"]
    }

    void "a client that accepts text/event-stream as much as JSON gets a stream for a subscription that only the configured parser limits let parse"() {
        given: "no token limit, and a document of more tokens than GraphQL Java's default limit"
        start(["graphql.execution.limits.max-tokens": 0])
        String document = "subscription S { ticks } " + (0..<3100).collect { "query Q${it} { hello }" }.join(" ")

        when:
        HttpResponse<String> response = httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", [query: document, operationName: "S"])
                .accept("application/graphql-response+json, text/event-stream"), String)

        then:
        response.contentType.get().name == "text/event-stream"
        events(response.body()).last() == [event: "complete", data: null]
    }

    void "a client that accepts text/event-stream as much as JSON gets JSON for a query it names, or a request that is not valid"() {
        given:
        start([:])

        when:
        HttpResponse<String> response = httpClient.toBlocking().exchange(HttpRequest.POST("/graphql",
                [query: "query Q { hello } subscription S { ticks }", operationName: "Q"])
                .accept("application/json, text/event-stream"), String)

        then:
        response.contentType.get().name == "application/json"
        response.body().contains('"hello":"world"')

        when:
        httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", [query: "subscription {"])
                .accept("application/graphql-response+json, text/event-stream"), String)

        then:
        HttpClientResponseException e = thrown()
        e.status.code == 400
        e.response.contentType.get().name == GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON
    }

    void "a client that accepts text/event-stream as much as JSON gets the response of the operation an interceptor selects: #description"() {
        given:
        start([:])

        when:
        HttpResponse<String> response = httpClient.toBlocking().exchange(HttpRequest.POST("/graphql",
                [query: "query Q { hello } subscription S { ticks }", operationName: sent, extensions: [switchTo: selected]])
                .accept("application/graphql-response+json, application/json, text/event-stream"), String)

        then:
        response.contentType.get().name == contentType
        response.body().contains(content)

        where:
        description                         | sent | selected | contentType                                    | content
        "a subscription for the query sent" | "Q"  | "S"      | "text/event-stream"                            | '"ticks":3'
        "a query for the subscription sent" | "S"  | "Q"      | GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON | '"hello":"world"'
    }

    void "a client that accepts text/event-stream as much as JSON has its body decoded once: #description"() {
        given:
        start(["graphql.http.batching.enabled": true])
        String marker = "decode-once-" + UUID.randomUUID()
        DECODED.clear()

        when:
        HttpResponse<String> response = httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", body.replace("MARKER", marker))
                .contentType("application/json")
                .accept("application/graphql-response+json, application/json, text/event-stream"), String)

        then:
        response.contentType.get().name == contentType
        response.body().contains(content)
        DECODED.findAll { it.contains(marker) }.size() == 1

        where:
        description      | body                                                                                        | contentType                                        | content
        "a query"        | '{"query":"{ hello }","extensions":{"m":"MARKER"}}'                                         | GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON | '"hello":"world"'
        "a subscription" | '{"query":"subscription { ticks }","extensions":{"m":"MARKER"}}'                            | "text/event-stream"                                | '"ticks":3'
        "a batch"        | '[{"query":"{ hello }","extensions":{"m":"MARKER"}},{"query":"{ hello }"}]'                 | GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON | '[{"data":{"hello":"world"}},{"data":{"hello":"world"}}]'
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

    void "a non-JSON SSE POST request is rejected with 415 Unsupported Media Type"() {
        when:
        start(["graphql.http.legacy-content-types": true])
        httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", "{ hello }")
                .contentType(io.micronaut.http.MediaType.APPLICATION_GRAPHQL_TYPE)
                .accept("text/event-stream"), String)

        then:
        HttpClientResponseException e = thrown()
        e.status.code == 415
    }

    private void start(Map<String, Object> properties) {
        embeddedServer = ApplicationContext.run(EmbeddedServer, ["spec.name": "GraphQLSseSpec"] + properties)
        httpClient = embeddedServer.applicationContext.createBean(HttpClient, embeddedServer.URL)
    }

    private HttpResponse<String> stream(Map body) {
        httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", body).accept("text/event-stream"), String)
    }

    /**
     * The events an EventSource dispatches for a body, as the HTML server-sent events parsing
     * algorithm finds them.
     */
    private static List<Map<String, String>> dispatched(String body) {
        List<Map<String, String>> events = []
        String type = ""
        StringBuilder data = new StringBuilder()
        for (String line : body.split(/\r\n|\r|\n/, -1)) {
            if (line.isEmpty()) {
                if (data.length() > 0) {
                    data.setLength(data.length() - 1)
                    events << [type: type ?: "message", data: data.toString()]
                }
                type = ""
                data.setLength(0)
                continue
            }
            if (line.startsWith(":")) {
                continue
            }
            int colon = line.indexOf(':')
            String field = colon < 0 ? line : line.substring(0, colon)
            String value = colon < 0 ? "" : line.substring(colon + 1)
            if (value.startsWith(" ")) {
                value = value.substring(1)
            }
            if (field == "event") {
                type = value
            } else if (field == "data") {
                data.append(value).append('\n')
            }
        }
        return events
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

    /**
     * Executes the operation that the switchTo extension of a request names instead of the one it names.
     */
    @Singleton
    @Requires(property = "spec.name", value = "GraphQLSseSpec")
    static class SwitchingInterceptor implements GraphQLInterceptor {

        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            Object switchTo = request.extensions?.get("switchTo")
            return chain.proceed(switchTo instanceof String ? request.mutate().operationName(switchTo).build() : request)
        }
    }

    /**
     * Turns the order of the events of a subscription on or off for a request that asks for it.
     */
    @Singleton
    @Primary
    @Requires(property = "spec.name", value = "GraphQLSseSpec")
    static class OrderCustomizer implements GraphQLExecutionInputCustomizer {

        @Override
        Publisher<ExecutionInput> customize(ExecutionInput executionInput, HttpRequest httpRequest, MutableHttpResponse<String> httpResponse) {
            String ordered = httpRequest.headers.get("X-Ordered")
            if (ordered in ["true", "false"]) {
                executionInput.graphQLContext.put(SubscriptionExecutionStrategy.KEEP_SUBSCRIPTION_EVENTS_ORDERED, "true" == ordered)
            }
            return Publishers.just(executionInput)
        }
    }

    /**
     * Records each JSON document it decodes.
     */
    @Singleton
    @Replaces(JacksonGraphQLJsonSerializer)
    @Requires(property = "spec.name", value = "GraphQLSseSpec")
    static class RecordingSerializer extends JacksonGraphQLJsonSerializer {

        RecordingSerializer(JsonMapper jsonMapper) {
            super(jsonMapper)
        }

        @Override
        <T> T deserialize(byte[] json, Class<T> requiredType) {
            DECODED.add(new String(json, java.nio.charset.StandardCharsets.UTF_8))
            return super.deserialize(json, requiredType)
        }

        @Override
        <T> T deserialize(String json, Class<T> requiredType) {
            DECODED.add(json)
            return super.deserialize(json, requiredType)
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
                type Subscription { ticks: Int, failing: Int, slow: Int, quiet: Int, open: Int, silent: Int, events: Event }
                type Event { id: Int, late: Int }
                ''')
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query").dataFetcher("hello", { "world" } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Mutation").dataFetcher("touch", { true } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Subscription")
                            .dataFetcher("ticks", { Flux.just(1, 2, 3) } as DataFetcher)
                            .dataFetcher("failing", { Flux.error(new IllegalStateException("boom")) } as DataFetcher)
                            .dataFetcher("slow", { Flux.just(1).delayElements(Duration.ofMillis(300)) } as DataFetcher)
                            .dataFetcher("quiet", { Flux.just(1).delayElements(Duration.ofSeconds(3)) } as DataFetcher)
                            .dataFetcher("open", { Flux.just(1).concatWith(Flux.never()).doOnCancel { OPEN_CANCELLED.countDown() } } as DataFetcher)
                            .dataFetcher("silent", {
                                Flux.never().doOnSubscribe { SILENT_SUBSCRIBED.countDown() }.doOnCancel { SILENT_CANCELLED.countDown() }
                            } as DataFetcher)
                            .dataFetcher("events", { Flux.just([id: 1], [id: 2], [id: 3]) } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Event").dataFetcher("late", { environment ->
                        LATE_FETCHED.countDown()
                        LATE[environment.source.id as int]
                    } as DataFetcher))
                    .build()
            GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }
}
