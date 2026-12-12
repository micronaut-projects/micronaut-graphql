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

import graphql.ExecutionResult
import graphql.GraphQL
import graphql.incremental.DelayedIncrementalPartialResult
import graphql.incremental.IncrementalExecutionResult
import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.StreamingHttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.json.JsonMapper
import io.micronaut.runtime.server.EmbeddedServer
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.data.SpanData
import org.reactivestreams.Subscription
import reactor.core.publisher.BaseSubscriber
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class IncrementalDeliverySpec extends Specification {

    static final String DEFER_ACCEPT = "multipart/mixed;deferSpec=20220824, application/json"
    static final String PART_HEADERS = "\r\nContent-Type: application/json; charset=utf-8\r\n\r\n"
    static final String DEFERRED = '{ book(id: "1") { title ... @defer(label: "later") { slow author { name } } } }'

    @AutoCleanup
    EmbeddedServer embeddedServer

    @AutoCleanup
    HttpClient httpClient

    IncrementalDeliveryFactory.IncrementalState state

    void "an operation that defers a fragment is answered with its initial result, then its incremental payload, as multipart/mixed"() {
        given:
        start()

        when:
        HttpResponse<byte[]> response = post([query: DEFERRED], DEFER_ACCEPT)
        String body = new String(response.body(), StandardCharsets.UTF_8)

        then:
        response.status.code == 200
        response.header(HttpHeaders.CONTENT_TYPE) == 'multipart/mixed; boundary="-"; deferSpec=20220824'
        response.header(HttpHeaders.VARY) == "Accept"
        body.startsWith("\r\n---" + PART_HEADERS)
        body.endsWith("\r\n-----\r\n")
        parts(body) == [
                [data: [book: [title: "Title 1"]], hasNext: true],
                [incremental: [[path: ["book"], label: "later", data: [slow: "slow 1", author: [name: "Author a1"]]]], hasNext: false],
        ]

        and: "the deferred field is fetched with the data loader of the operation's registry, which is released once the payloads end"
        state.batches == [["a1"]]
        state.registries.size() == 1
        eventually { state.registries[0].closed }
    }

    void "each deferred fragment of a list is delivered, and the data loader batches what it can"() {
        given:
        start()

        when:
        List<Map> parts = parts(new String(post([query: '{ books { id ... @defer { author { name } } } }'], DEFER_ACCEPT).body(), StandardCharsets.UTF_8))

        then:
        parts[0] == [data: [books: [[id: "1"], [id: "2"]]], hasNext: true]
        parts.last().hasNext == false
        parts.tail().collectMany { it.incremental }.collectEntries { [(it.path), it.data] } == [
                (["books", 0]): [author: [name: "Author a1"]],
                (["books", 1]): [author: [name: "Author a2"]],
        ]
        state.batches.flatten().sort() == ["a1", "a2"]
    }

    void "each part is sent as soon as it is produced, and a client that goes away cancels the execution and releases the registry"() {
        given:
        start()
        state.release = new CountDownLatch(1)
        StreamingHttpClient streaming = embeddedServer.applicationContext.createBean(StreamingHttpClient, embeddedServer.URL)
        StringBuffer received = new StringBuffer()
        CountDownLatch initial = new CountDownLatch(1)

        when:
        def subscription = Flux.from(streaming.dataStream(HttpRequest.POST("/graphql", [query: DEFERRED])
                .header(HttpHeaders.ACCEPT, DEFER_ACCEPT)))
                .subscribe { buffer ->
                    received.append(buffer.toString(StandardCharsets.UTF_8))
                    if (received.toString().contains('"hasNext":true}\r\n---')) {
                        initial.countDown()
                    }
                }

        then: "the initial result arrives, with the delimiter that ends its part, while the deferred field is still fetched"
        initial.await(10, TimeUnit.SECONDS)
        !received.toString().contains("incremental")
        state.registries.size() == 1
        !state.registries[0].closed

        when: "the client disconnects"
        subscription.dispose()
        streaming.close()

        then:
        eventually { state.registries[0].closed }
        eventually { state.inputs.last().cancelled }

        cleanup:
        state?.release?.countDown()
    }

    void "a request whose Accept header does not allow multipart/mixed is refused with 406 before its operation runs"() {
        given:
        start()

        when:
        post([query: DEFERRED], accept)

        then:
        HttpClientResponseException e = thrown()
        e.status.code == 406
        e.response.getBody(Map).get().errors*.message == ["The operation defers a fragment with @defer, and the request does not accept incremental results"]
        state.slowCalls.get() == 0
        state.batches.isEmpty()
        eventually { state.registries.every { it.closed } }

        where:
        accept << [
                "application/json",
                "application/graphql-response+json, */*",
                "multipart/*, application/json",
                "multipart/mixed;deferSpec=20990101, application/json",
                "multipart/mixed;incrementalSpec=v0.2, application/json",
        ]
    }

    void "a fragment whose @defer is turned off, or one in a fragment spread, is checked as GraphQL Java runs it"() {
        given:
        start()

        expect: "@defer(if: false) runs the fragment with the rest"
        json(post([query: 'query($d: Boolean) { book(id: "1") { title ... @defer(if: $d) { slow } } }', variables: [d: false]], "application/json")) ==
                [data: [book: [title: "Title 1", slow: "slow 1"]]]

        when: "a deferred fragment spread"
        post([query: '{ book(id: "1") { ...Later @defer } } fragment Later on Book { slow }'], "application/json")

        then:
        HttpClientResponseException e = thrown()
        e.status.code == 406

        when: "a deferred inline fragment in a named fragment"
        post([query: '{ book(id: "1") { ...Named } } fragment Named on Book { title ... @defer { slow } }'], "application/json")

        then:
        e = thrown()
        e.status.code == 406
    }

    void "a result without deferred fragments is a JSON response, unless the client accepts only multipart/mixed"() {
        given:
        start()

        when:
        HttpResponse<byte[]> response = post([query: "{ hello }"], DEFER_ACCEPT)

        then:
        response.header(HttpHeaders.CONTENT_TYPE) == "application/json;charset=utf-8"
        json(response) == [data: [hello: "world"]]

        when:
        response = post([query: "{ hello }"], "multipart/mixed")

        then:
        response.header(HttpHeaders.CONTENT_TYPE).startsWith("multipart/mixed")
        parts(new String(response.body(), StandardCharsets.UTF_8)) == [[data: [hello: "world"]]]

        when: "an operation that is not executed has a status code, whatever the client accepts"
        post([query: "{ nope }"], "multipart/mixed")

        then:
        HttpClientResponseException e = thrown()
        e.status.code == 422
    }

    void "the errors of a deferred fragment are in its payload, masked as those of the initial result are"() {
        given:
        start()

        when:
        List<Map> parts = parts(new String(post([query: '{ book(id: "1") { title ... @defer { failing } } }'], DEFER_ACCEPT).body(), StandardCharsets.UTF_8))

        then:
        parts.size() == 2
        parts[0] == [data: [book: [title: "Title 1"]], hasNext: true]
        parts[1].hasNext == false
        parts[1].incremental.size() == 1
        parts[1].incremental[0].path == ["book"]
        parts[1].incremental[0].data == [failing: null]
        parts[1].incremental[0].errors.size() == 1
        parts[1].incremental[0].errors[0].message == "Internal server error"
        parts[1].incremental[0].errors[0].path == ["book", "failing"]
        !parts.toString().contains("secret")
    }

    void "a request for server-sent events gets a next event for the initial result and for each incremental payload"() {
        given:
        start()

        when:
        HttpResponse<String> response = httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", [query: DEFERRED])
                .accept("text/event-stream"), String)

        then:
        response.contentType.get().name == "text/event-stream"
        events(response.body()) == [
                [event: "next", data: [data: [book: [title: "Title 1"]], hasNext: true]],
                [event: "next", data: [incremental: [[path: ["book"], label: "later", data: [slow: "slow 1", author: [name: "Author a1"]]]], hasNext: false]],
                [event: "complete", data: null],
        ]
        eventually { state.registries[0].closed }
    }

    void "the executor gives an incremental result, whose registry is released once its payloads end"() {
        given:
        start()
        GraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor)

        when:
        ExecutionResult result = executor.execute(GraphQLRequest.builder(DEFERRED).incrementalDelivery(true).build()).toCompletableFuture().join()

        then:
        result instanceof IncrementalExecutionResult
        result.toSpecification() == [data: [book: [title: "Title 1"]], hasNext: true]
        !state.registries[0].closed

        when:
        List<DelayedIncrementalPartialResult> payloads = Flux.from(((IncrementalExecutionResult) result).incrementalItemPublisher).collectList().block()

        then:
        payloads*.toSpecification() == [[incremental: [[path: ["book"], label: "later", data: [slow: "slow 1", author: [name: "Author a1"]]]], hasNext: false]]
        state.registries[0].closed
    }

    void "a request to the executor that cannot deliver incremental results is refused, unless its operation defers nothing"() {
        given:
        start()
        GraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor)

        when:
        ExecutionResult result = executor.execute(GraphQLRequest.builder(DEFERRED).build()).toCompletableFuture().join()

        then:
        !result.dataPresent
        result.errors*.errorType == [GraphQLErrorType.INCREMENTAL_DELIVERY_NOT_ACCEPTED]
        state.slowCalls.get() == 0
        state.registries[0].closed

        when:
        result = executor.execute(GraphQLRequest.builder('{ book(id: "1") { title } }').build()).toCompletableFuture().join()

        then:
        !(result instanceof IncrementalExecutionResult)
        result.data == [book: [title: "Title 1"]]
    }

    void "cancelling the incremental payloads cancels the execution and releases the registry"() {
        given:
        start()
        state.release = new CountDownLatch(1)
        GraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor)
        List<Object> received = new CopyOnWriteArrayList<>()

        when:
        IncrementalExecutionResult result = executor.execute(GraphQLRequest.builder(DEFERRED).incrementalDelivery(true).build())
                .toCompletableFuture().join() as IncrementalExecutionResult
        def subscriber = new BaseSubscriber<DelayedIncrementalPartialResult>() {
            @Override
            protected void hookOnSubscribe(Subscription subscription) {
                request(1)
            }

            @Override
            protected void hookOnNext(DelayedIncrementalPartialResult value) {
                received.add(value)
            }
        }
        result.incrementalItemPublisher.subscribe(subscriber)

        then:
        eventually { state.slowCalls.get() == 1 }
        !state.registries[0].closed

        when:
        subscriber.dispose()

        then:
        state.registries[0].closed
        state.inputs.last().cancelled
        received.isEmpty()

        cleanup:
        state?.release?.countDown()
    }

    void "incremental delivery is off by default, and a deferred fragment then runs with the rest of its operation"() {
        given:
        start(false)

        expect: "GraphQL Java declares @defer in every schema"
        embeddedServer.applicationContext.getBean(GraphQL).graphQLSchema.getDirective("defer") != null

        when:
        HttpResponse<byte[]> response = post([query: DEFERRED], accept)

        then:
        response.status.code == 200
        response.header(HttpHeaders.CONTENT_TYPE) == "application/json;charset=utf-8"
        json(response) == [data: [book: [title: "Title 1", slow: "slow 1", author: [name: "Author a1"]]]]
        state.registries[0].closed

        where:
        accept << [DEFER_ACCEPT, "application/json"]
    }

    void "an interceptor sees the initial result, and may change it without losing the incremental payloads"() {
        given:
        start(true, ["spec.incremental-interceptor": "true"])

        when:
        List<Map> parts = parts(new String(post([query: DEFERRED], DEFER_ACCEPT).body(), StandardCharsets.UTF_8))

        then:
        parts == [
                [data: [book: [title: "Title 1"]], extensions: [intercepted: true], hasNext: true],
                [incremental: [[path: ["book"], label: "later", data: [slow: "slow 1", author: [name: "Author a1"]]]], hasNext: false],
        ]
    }

    void "a deferred field is traced as a child of its operation's span"() {
        given:
        start(true, ["spec.incremental-tracing": "true"])
        InMemorySpanExporter spans = embeddedServer.applicationContext.getBean(InMemorySpanExporter)

        when:
        parts(new String(post([query: DEFERRED], DEFER_ACCEPT).body(), StandardCharsets.UTF_8))

        then:
        eventually { spans.finishedSpanItems.any { it.name == "Book.slow" } }
        SpanData operation = spans.finishedSpanItems.find { it.name == "query" }
        SpanData slow = spans.finishedSpanItems.find { it.name == "Book.slow" }
        operation != null
        slow.parentSpanId == operation.spanId
        slow.traceId == operation.traceId
    }

    private void start(boolean enabled = true, Map<String, Object> properties = [:]) {
        embeddedServer = ApplicationContext.run(EmbeddedServer, [
                "spec.incremental"                    : "true",
                "graphql.execution.incremental.enabled": enabled,
        ] + properties)
        httpClient = embeddedServer.applicationContext.createBean(HttpClient, embeddedServer.URL)
        state = embeddedServer.applicationContext.getBean(IncrementalDeliveryFactory.IncrementalState)
    }

    private HttpResponse<byte[]> post(Map body, String accept) {
        httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", body).header(HttpHeaders.ACCEPT, accept), byte[])
    }

    private Map json(HttpResponse<byte[]> response) {
        embeddedServer.applicationContext.getBean(JsonMapper).readValue(response.body(), Map)
    }

    /**
     * Reads the parts of a multipart/mixed response with the boundary "-".
     */
    private List<Map> parts(String body) {
        assert body.startsWith("\r\n---" + PART_HEADERS)
        assert body.endsWith("\r\n-----\r\n")
        String inner = body.substring("\r\n---".length(), body.length() - "\r\n-----\r\n".length())
        JsonMapper mapper = embeddedServer.applicationContext.getBean(JsonMapper)
        inner.split("\r\n---", -1).collect { String part ->
            assert part.startsWith(PART_HEADERS)
            mapper.readValue(part.substring(PART_HEADERS.length()), Map)
        }
    }

    private List<Map> events(String body) {
        JsonMapper mapper = embeddedServer.applicationContext.getBean(JsonMapper)
        body.split("\n\n").findAll { !it.isBlank() }.collect { String event ->
            Map<String, String> fields = event.readLines().collectEntries { String line ->
                int colon = line.indexOf(':')
                [(line.substring(0, colon)): line.substring(colon + 1).trim()]
            }
            [event: fields.event, data: fields.data ? mapper.readValue(fields.data, Map) : null]
        }
    }

    private static boolean eventually(Closure<Boolean> condition) {
        long deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) {
                return true
            }
            Thread.sleep(20)
        }
        return condition()
    }
}
