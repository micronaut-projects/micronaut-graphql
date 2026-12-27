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
import graphql.ExceptionWhileDataFetching
import graphql.GraphQL
import graphql.execution.ResultPath
import graphql.incremental.DeferPayload
import graphql.incremental.DelayedIncrementalPartialResult
import graphql.incremental.DelayedIncrementalPartialResultImpl
import graphql.execution.incremental.IncrementalExecutionContextKeys
import graphql.incremental.IncrementalExecutionResult
import graphql.incremental.StreamPayload
import graphql.language.SourceLocation
import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.MediaType
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.client.multipart.MultipartBody
import org.reactivestreams.Publisher
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.StreamingHttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.json.JsonMapper
import io.micronaut.runtime.server.EmbeddedServer
import io.micrometer.core.instrument.MeterRegistry
import io.micronaut.graphql.micrometer.GraphQLMetrics
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.data.SpanData
import org.reactivestreams.Subscription
import reactor.core.publisher.BaseSubscriber
import java.time.Duration
import reactor.core.publisher.Flux
import reactor.core.Disposable
import reactor.core.Disposables
import reactor.core.scheduler.Scheduler
import reactor.core.scheduler.Schedulers
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.nio.charset.StandardCharsets
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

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
                "multipart/mixed, multipart/mixed;deferSpec=20220824;q=0, application/json",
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

    void "a stream of server-sent events is sent keep-alive comments while a deferred fragment is fetched"() {
        given:
        start(true, ["graphql.http.sse.keep-alive": "50ms"])
        state.release = new CountDownLatch(1)
        // the client of Micronaut leaves out the line breaks of an event stream
        HttpURLConnection connection = new URI("$embeddedServer.URL/graphql").toURL().openConnection() as HttpURLConnection
        connection.readTimeout = 10_000
        connection.doOutput = true
        connection.setRequestProperty(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON)
        connection.setRequestProperty(HttpHeaders.ACCEPT, MediaType.TEXT_EVENT_STREAM)
        connection.outputStream.withCloseable { it.write(embeddedServer.applicationContext.getBean(JsonMapper).writeValueAsBytes([query: DEFERRED])) }

        when:
        BufferedReader reader = connection.inputStream.newReader("UTF-8")
        StringBuilder received = new StringBuilder()
        int comments = 0
        while (comments < 2) {
            String line = reader.readLine()
            assert line != null: "the stream ended after: " + received
            received.append(line).append('\n')
            if (line == ": keep-alive") {
                comments++
                // the empty line that ends the comment
                received.append(reader.readLine()).append('\n')
            }
        }

        then: "comments follow the initial result, while the fragment is held"
        events(received.toString()).findAll { it.event } == [[event: "next", data: [data: [book: [title: "Title 1"]], hasNext: true]]]

        when:
        state.release.countDown()
        // one deadline for the whole of it, as a comment would start the read timeout again
        List<Map> rest = events(CompletableFuture.supplyAsync { reader.text }.get(10, TimeUnit.SECONDS))

        then: "the fragment and the end of the stream follow, and no comment after it"
        rest.findAll { it.event } == [
                [event: "next", data: [incremental: [[path: ["book"], label: "later", data: [slow: "slow 1", author: [name: "Author a1"]]]], hasNext: false]],
                [event: "complete", data: null],
        ]
        rest.last().event == "complete"
        eventually { state.registries[0].closed }

        cleanup:
        state?.release?.countDown()
        connection?.disconnect()
    }

    void "a client that accepts server-sent events as much as JSON gets events for an operation that defers a fragment, and JSON for another"() {
        given:
        start()

        when:
        HttpResponse<String> response = httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", [query: DEFERRED])
                .accept("text/event-stream, application/json"), String)

        then:
        response.contentType.get().name == "text/event-stream"
        events(response.body()) == [
                [event: "next", data: [data: [book: [title: "Title 1"]], hasNext: true]],
                [event: "next", data: [incremental: [[path: ["book"], label: "later", data: [slow: "slow 1", author: [name: "Author a1"]]]], hasNext: false]],
                [event: "complete", data: null],
        ]
        eventually { state.registries[0].closed }

        when:
        HttpResponse<String> ordinary = httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", [query: "{ hello }"])
                .accept("text/event-stream, application/json"), String)

        then:
        ordinary.contentType.get().name == "application/json"
        ordinary.body() == '{"data":{"hello":"world"}}'
    }

    void "a client that accepts server-sent events less than JSON gets events for an operation that defers a fragment, and JSON for another"() {
        given:
        start()

        when:
        HttpResponse<String> response = httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", [query: DEFERRED])
                .accept("application/json, text/event-stream;q=0.5"), String)

        then:
        response.contentType.get().name == "text/event-stream"
        events(response.body())*.event == ["next", "next", "complete"]
        eventually { state.registries[0].closed }

        when:
        HttpResponse<String> ordinary = httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", [query: "{ hello }"])
                .accept("application/json, text/event-stream;q=0.5"), String)

        then:
        ordinary.contentType.get().name == "application/json"
        ordinary.body() == '{"data":{"hello":"world"}}'
    }

    void "an operation that defers a fragment gets the streaming format that the client prefers: #accept"() {
        given:
        start()

        when:
        HttpResponse<String> response = httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", [query: DEFERRED])
                .accept(accept), String)

        then:
        response.contentType.get().name == contentType

        where:
        accept                                                        | contentType
        "text/event-stream, application/json, multipart/mixed;q=0.1" | "text/event-stream"
        "application/json, text/event-stream;q=0.5, multipart/mixed" | "multipart/mixed"
        "text/event-stream, application/json, multipart/mixed"       | "multipart/mixed"
        "multipart/mixed, text/event-stream;q=0.5"                    | "multipart/mixed"
        // server-sent events are written in UTF-8
        "text/event-stream;charset=utf-16, multipart/mixed;q=0.5"     | "multipart/mixed"
        "text/event-stream;charset=utf-8, multipart/mixed;q=0.5"      | "text/event-stream"
        "multipart/mixed, multipart/mixed;deferSpec=20220824;boundary=other;q=0" | "multipart/mixed"
        "multipart/mixed;q=0, multipart/mixed;boundary=\"-\";deferSpec=20220824" | "multipart/mixed"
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

    void "cancelling an operation that defers fragments before its initial result releases the registry"() {
        given:
        start()
        state.release = new CountDownLatch(1)
        GraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor)
        // the initial result waits for the slow field
        String document = '{ book(id: "1") { slow ... @defer { a: delayed(ms: 10) } } }'

        when:
        CompletableFuture<ExecutionResult> result = executor.execute(GraphQLRequest.builder(document).incrementalDelivery(true).build())
                .toCompletableFuture()

        then:
        eventually { state.slowCalls.get() == 1 }
        !result.done
        !state.registries[0].closed

        when:
        result.cancel(false)

        then:
        result.cancelled
        eventually { state.registries[0].closed }
        state.inputs.last().cancelled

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

    void "a @defer that @skip or @include excludes does not refuse a JSON request: #document"() {
        given:
        start()

        when:
        HttpResponse<byte[]> response = post([query: document, variables: variables], "application/json")

        then:
        response.status.code == 200
        json(response) == [data: data]
        state.slowCalls.get() == 0

        where:
        document                                                                                     | variables | data
        '{ hello book(id: "1") @skip(if: true) { title ... @defer { slow } } }'                      | [:]       | [hello: "world"]
        '{ hello book(id: "1") @include(if: false) { title ... @defer { slow } } }'                  | [:]       | [hello: "world"]
        'query($s: Boolean!) { hello book(id: "1") @skip(if: $s) { ... @defer { slow } } }'          | [s: true] | [hello: "world"]
        'query($i: Boolean!) { hello book(id: "1") @include(if: $i) { ...Later } } fragment Later on Book { ... @defer { slow } }' | [i: false] | [hello: "world"]
        '{ hello book(id: "1") { ... @defer @skip(if: true) { slow } } }'                            | [:]       | [hello: "world", book: [:]]
    }

    void "a @defer that @skip or @include keeps is still refused for a JSON request"() {
        given:
        start()

        when:
        post([query: 'query($s: Boolean!) { book(id: "1") @skip(if: $s) { ... @defer { slow } } }', variables: [s: false]], "application/json")

        then:
        HttpClientResponseException e = thrown()
        e.status.code == 406
    }

    void "a reader of whole lines gets the initial part while the deferred field is still fetched"() {
        given:
        start()
        state.release = new CountDownLatch(1)
        StreamingHttpClient streaming = embeddedServer.applicationContext.createBean(StreamingHttpClient, embeddedServer.URL)
        StringBuffer received = new StringBuffer()

        when:
        def subscription = Flux.from(streaming.dataStream(HttpRequest.POST("/graphql", [query: DEFERRED])
                .header(HttpHeaders.ACCEPT, DEFER_ACCEPT)))
                .subscribe { buffer -> received.append(buffer.toString(StandardCharsets.UTF_8)) }

        then: "the delimiter line after the initial part is complete, so a line-based MIME reader returns the part"
        eventually { linesReadParts(received.toString()).size() == 1 }
        linesReadParts(received.toString()) == [[data: [book: [title: "Title 1"]], hasNext: true]]
        state.slowCalls.get() == 1

        when:
        state.release.countDown()

        then: "the last part is closed by the close delimiter line"
        eventually { received.toString().endsWith("\r\n-----\r\n") }
        linesReadParts(received.toString()).size() == 2

        cleanup:
        subscription?.dispose()
        streaming?.close()
        state?.release?.countDown()
    }

    void "a batch is refused with 406 before any of its operations runs when only multipart/mixed is accepted"() {
        given:
        start(true, ["graphql.http.batching.enabled": true])

        when:
        httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", [[query: "mutation { touch }"], [query: "{ hello }"]])
                .header(HttpHeaders.ACCEPT, "multipart/mixed"), byte[])

        then:
        HttpClientResponseException e = thrown()
        e.status.code == 406
        state.touches.get() == 0

        expect: "a batch whose client accepts JSON runs"
        embeddedServer.applicationContext.getBean(JsonMapper).readValue(post([[query: "mutation { touch }"]], DEFER_ACCEPT).body(), Object) ==
                [[data: [touch: true]]]
        state.touches.get() == 1
    }

    void "a multipart upload request whose client accepts only multipart/mixed gets its deferred payloads"() {
        given:
        start(true, ["graphql.http.multipart.enabled": true])

        when:
        HttpResponse<byte[]> response = httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", MultipartBody.builder()
                .addPart("operations", embeddedServer.applicationContext.getBean(JsonMapper).writeValueAsString([query: DEFERRED]))
                .addPart("map", "{}")
                .build())
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true")
                .header(HttpHeaders.ACCEPT, "multipart/mixed"), byte[])

        then:
        response.status.code == 200
        response.header(HttpHeaders.CONTENT_TYPE).startsWith("multipart/mixed")
        parts(new String(response.body(), StandardCharsets.UTF_8)) == [
                [data: [book: [title: "Title 1"]], hasNext: true],
                [hasNext: false, incremental: [[path: ["book"], label: "later", data: [slow: "slow 1", author: [name: "Author a1"]]]]],
        ]
    }

    void "a payload that cannot be written as JSON ends the stream with an error part and the close delimiter"() {
        given:
        start()

        when:
        HttpResponse<byte[]> response = post([query: '{ book(id: "1") { title ... @defer { opaque } } }'], DEFER_ACCEPT)
        String body = new String(response.body(), StandardCharsets.UTF_8)

        then: "the initial part was sent, then a last part with a masked error"
        response.status.code == 200
        body.endsWith("\r\n-----\r\n")
        parts(body) == [
                [data: [book: [title: "Title 1"]], hasNext: true],
                [errors: [[message: "Internal server error"]], hasNext: false],
        ]
    }

    void "a legacy application/graphql request that defers a fragment gets a multipart response, also when it accepts text/event-stream: #accept"() {
        given:
        start(true, ["graphql.http.legacy-content-types": true])

        when:
        HttpResponse<String> response = httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", DEFERRED)
                .contentType("application/graphql")
                .header(HttpHeaders.ACCEPT, accept), String)

        then:
        response.status().code == 200
        response.contentType.get().name == "multipart/mixed"
        response.body().contains('"label":"later"')

        where:
        accept << ["multipart/mixed", "multipart/mixed, text/event-stream;q=0.5"]
    }

    void "a multipart response has the configured partial success status, even with legacy status codes for JSON"() {
        given:
        start(true, ["graphql.http.partial-success-status": 294, "graphql.http.legacy-status-codes": true])

        when:
        HttpResponse<byte[]> response = post([query: '{ book(id: "1") { title failing ... @defer { slow } } }'], DEFER_ACCEPT)

        then:
        response.code() == 294
        response.header(HttpHeaders.CONTENT_TYPE).startsWith("multipart/mixed")

        when: "a JSON response keeps the legacy status"
        response = post([query: '{ book(id: "1") { title failing } }'], DEFER_ACCEPT)

        then:
        response.code() == 200
        response.header(HttpHeaders.CONTENT_TYPE).startsWith("application/json")
    }

    void "an initial result with field errors has the configured partial success status"() {
        given:
        start(true, ["graphql.http.partial-success-status": 294])

        when:
        HttpResponse<byte[]> response = post([query: '{ book(id: "1") { title failing ... @defer { slow } } }'], DEFER_ACCEPT)

        then:
        response.code() == 294
        response.header(HttpHeaders.CONTENT_TYPE).startsWith("multipart/mixed")
        List<Map> parts = parts(new String(response.body(), StandardCharsets.UTF_8))
        parts[0].data == [book: [title: "Title 1", failing: null]]
        parts[0].errors*.message == ["Internal server error"]
        parts[1].incremental[0].data == [slow: "slow 1"]
    }

    void "the get route declares a body type that covers the multipart stream it may answer with"() {
        given:
        start()
        GraphQLController controller = embeddedServer.applicationContext.getBean(GraphQLController)

        expect:
        GraphQLController.getMethod("get", String, String, String, String, String, HttpRequest).genericReturnType.typeName ==
                "java.util.concurrent.CompletionStage<io.micronaut.http.MutableHttpResponse<?>>"
        GraphQLController.getMethod("postMultipart", io.micronaut.http.server.multipart.MultipartBody, HttpRequest).genericReturnType.typeName ==
                "java.util.concurrent.CompletionStage<io.micronaut.http.MutableHttpResponse<?>>"

        when:
        MutableHttpResponse<?> response = controller.get(DEFERRED, null, null, null, null,
                HttpRequest.GET("/graphql").header(HttpHeaders.ACCEPT, DEFER_ACCEPT)).toCompletableFuture().join()

        then:
        response.body() instanceof Publisher
        new String(Flux.from((Publisher<byte[]>) response.body()).reduce(new ByteArrayOutputStream()) { out, bytes -> out.write(bytes); out }
                .block().toByteArray(), StandardCharsets.UTF_8).endsWith("\r\n-----\r\n")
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
        eventually { spans.finishedSpanItems.any { it.name == "query" } && spans.finishedSpanItems.any { it.name == "Book.slow" } }
        SpanData operation = spans.finishedSpanItems.find { it.name == "query" }
        SpanData slow = spans.finishedSpanItems.find { it.name == "Book.slow" }
        operation != null
        slow.parentSpanId == operation.spanId
        slow.traceId == operation.traceId
        operation.endEpochNanos >= slow.endEpochNanos
    }

    void "the span of a deferred field that starts before the initial result lasts longer than that: until it is #end"() {
        given:
        start(true, ["spec.incremental-tracing": "true"])
        InMemorySpanExporter spans = embeddedServer.applicationContext.getBean(InMemorySpanExporter)
        state.release = new CountDownLatch(1)
        GraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor)

        GraphQLRequest request = GraphQLRequest.builder(DEFERRED).incrementalDelivery(true).build()
        request.configureExecutionInput { it.graphQLContext([(IncrementalExecutionContextKeys.ENABLE_EAGER_DEFER_START): true]) }

        when: "the initial result is given while the deferred field is fetched"
        IncrementalExecutionResult result = executor.execute(request).toCompletableFuture().join() as IncrementalExecutionResult

        then:
        state.slowCalls.get() == 1
        !spans.finishedSpanItems.any { it.name == "Book.slow" }

        when:
        def subscriber = new BaseSubscriber<DelayedIncrementalPartialResult>() { }
        result.incrementalItemPublisher.subscribe(subscriber)

        then:
        !spans.finishedSpanItems.any { it.name == "Book.slow" }

        when:
        if (end == "cancelled") {
            subscriber.dispose()
        } else {
            state.release.countDown()
        }

        then:
        eventually { spans.finishedSpanItems.count { it.name == "Book.slow" } == 1 }

        cleanup:
        state?.release?.countDown()

        where:
        end << ["fetched", "cancelled"]
    }

    void "deferred stream enforces graphql.execution.timeout and emits a masked timeout error"() {
        given:
        start(true, ["graphql.execution.timeout": "100ms"])
        state.release = new CountDownLatch(1)

        when:
        HttpResponse<byte[]> response = post([query: DEFERRED], DEFER_ACCEPT)
        String body = new String(response.body(), StandardCharsets.UTF_8)
        List<Map> received = parts(body)

        then:
        response.status.code == 200
        body.endsWith("\r\n-----\r\n")
        received.size() == 2
        received[0] == [data: [book: [title: "Title 1"]], hasNext: true]
        received[1].hasNext == false
        received[1].incremental[0].errors[0].message == "The operation did not complete within PT0.1S"
        state.inputs.size() == 1
        state.inputs[0].isCancelled()

        cleanup:
        state?.release?.countDown()
    }

    void "a deferred fragment that fails marks the operation span as an error, though the initial result is clean"() {
        given:
        start(true, ["spec.incremental-tracing": "true"])
        InMemorySpanExporter spans = embeddedServer.applicationContext.getBean(InMemorySpanExporter)

        when:
        List<Map> received = parts(new String(post([query: '{ book(id: "1") { title ... @defer { failing } } }'], DEFER_ACCEPT).body(),
                StandardCharsets.UTF_8))

        then:
        received[0] == [data: [book: [title: "Title 1"]], hasNext: true]
        received[1].incremental[0].errors.size() == 1
        eventually { spans.finishedSpanItems.any { it.name == "query" } }
        spans.finishedSpanItems.find { it.name == "query" }.status.statusCode == io.opentelemetry.api.trace.StatusCode.ERROR
    }

    void "a timeout during a deferred fragment reports the error at the fragment's path"() {
        given:
        start(true, ["graphql.execution.timeout": "200ms"])
        state.release = new CountDownLatch(1)
        GraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor)
        String document = '{ book(id: "1") { title ... @defer(label: "fast") { a: delayed(ms: 10) } ... @defer(label: "later") { slow } } }'

        when:
        IncrementalExecutionResult result = executor.execute(GraphQLRequest.builder(document).incrementalDelivery(true).build())
                .toCompletableFuture().join() as IncrementalExecutionResult
        List<Map> payloads = Flux.from(result.incrementalItemPublisher).collectList().block(Duration.ofSeconds(5))*.toSpecification()

        then: "the fragment that was delivered is not reported, and the one that timed out is, at its path"
        payloads.size() == 2
        payloads[0].incremental[0].label == "fast"
        payloads[1].hasNext == false
        payloads[1].incremental.size() == 1
        payloads[1].incremental[0].path == ["book"]
        payloads[1].incremental[0].label == "later"
        payloads[1].incremental[0].errors[0].message == "The operation did not complete within PT0.2S"
        payloads[1].incremental[0].errors[0].path == ["book"]
        payloads[1].incremental[0].errors[0].extensions.classification == "TIMEOUT"

        cleanup:
        state?.release?.countDown()
    }

    void "the deadline ends the payloads while the error of a deferred fragment is still being resolved"() {
        given:
        start(true, ["graphql.execution.timeout": "300ms", "spec.incremental-slow-resolver": "true"])
        state.release = new CountDownLatch(1)
        GraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor)
        String document = '{ book(id: "1") { title ... @defer(label: "later") { failing } } }'
        CompletableFuture<List<DelayedIncrementalPartialResult>> received = new CompletableFuture<>()

        when: "a thread subscribes that the resolver may block"
        IncrementalExecutionResult result = executor.execute(GraphQLRequest.builder(document).incrementalDelivery(true).build())
                .toCompletableFuture().join() as IncrementalExecutionResult
        Thread.start {
            Flux.from(result.incrementalItemPublisher).collectList().subscribe({ received.complete(it) }, { received.completeExceptionally(it) })
        }
        List<Map> payloads = received.get(5, TimeUnit.SECONDS)*.toSpecification()

        then: "the caller gets the timeout, and not the error, before the resolver returns"
        state.resolving.count == 0
        state.release.count == 1
        payloads.size() == 1
        payloads[0].hasNext == false
        payloads[0].incremental.size() == 1
        payloads[0].incremental[0].label == "later"
        payloads[0].incremental[0].errors*.message == ["The operation did not complete within PT0.3S"]
        state.inputs[0].isCancelled()

        cleanup:
        state?.release?.countDown()
    }

    void "a timeout reports the unlabeled fragment that was not delivered, though another of the same object was"() {
        given:
        start(true, ["graphql.execution.timeout": "200ms"])
        state.release = new CountDownLatch(1)
        GraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor)
        String document = '{ book(id: "1") { title ... @defer { a: delayed(ms: 10) } ... @defer { slow } } }'

        when:
        IncrementalExecutionResult result = executor.execute(GraphQLRequest.builder(document).incrementalDelivery(true).build())
                .toCompletableFuture().join() as IncrementalExecutionResult
        List<Map> payloads = Flux.from(result.incrementalItemPublisher).collectList().block(Duration.ofSeconds(5))*.toSpecification()

        then: "the first fragment is delivered, and the second times out at its path"
        payloads.size() == 2
        payloads[0].incremental[0].data == [a: "after 10"]
        payloads[1].hasNext == false
        payloads[1].incremental.size() == 1
        payloads[1].incremental[0].path == ["book"]
        payloads[1].incremental[0].errors[0].path == ["book"]
        payloads[1].incremental[0].errors[0].extensions.classification == "TIMEOUT"

        cleanup:
        state?.release?.countDown()
    }

    void "a payload that arrives after the deadline, before the timer fires, is reported as timed out at its path"() {
        given:
        start(true, ["graphql.execution.timeout": "300ms"])
        state.release = new CountDownLatch(1)
        GraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor)
        String document = '{ book(id: "1") { title ... @defer(label: "later") { slow } } }'
        // the timers of the payloads never fire: the deadline passes, and the timer does not
        Schedulers.setFactory(new Schedulers.Factory() {
            @Override
            Scheduler newParallel(int parallelism, ThreadFactory threadFactory) {
                new FrozenTimers()
            }
        })

        when:
        IncrementalExecutionResult result = executor.execute(GraphQLRequest.builder(document).incrementalDelivery(true).build())
                .toCompletableFuture().join() as IncrementalExecutionResult
        CompletableFuture<List<DelayedIncrementalPartialResult>> received = Flux.from(result.incrementalItemPublisher).collectList().toFuture()
        Thread.sleep(500)
        state.release.countDown()
        List<Map> payloads = received.get(5, TimeUnit.SECONDS)*.toSpecification()

        then: "the payload is not delivered, and its fragment is reported as timed out"
        payloads.size() == 1
        payloads[0].hasNext == false
        payloads[0].incremental.size() == 1
        payloads[0].incremental[0].path == ["book"]
        payloads[0].incremental[0].label == "later"
        payloads[0].incremental[0].data == null
        payloads[0].incremental[0].errors[0].extensions.classification == "TIMEOUT"

        cleanup:
        Schedulers.resetFactory()
        state?.release?.countDown()
    }

    void "no timeout follows the last payload, though its subscriber takes longer than the deadline for it"() {
        given:
        start(true, ["graphql.execution.timeout": "1s", "spec.incremental-metrics": "true"])
        GraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor)
        MeterRegistry meters = embeddedServer.applicationContext.getBean(MeterRegistry)
        // a timer that starts once the deadline has passed fires at once, before the payloads can complete
        Schedulers.setFactory(new Schedulers.Factory() {
            @Override
            Scheduler newParallel(int parallelism, ThreadFactory threadFactory) {
                new DueTimers()
            }
        })

        when:
        IncrementalExecutionResult result = executor.execute(GraphQLRequest.builder(DEFERRED).incrementalDelivery(true).build())
                .toCompletableFuture().join() as IncrementalExecutionResult
        List<Map> payloads = Flux.from(result.incrementalItemPublisher)
                .doOnNext { Thread.sleep(1200) }
                .collectList().block(Duration.ofSeconds(5))*.toSpecification()

        then:
        payloads.size() == 1
        payloads[0].hasNext == false
        payloads[0].incremental[0].data == [slow: "slow 1", author: [name: "Author a1"]]

        and: "the operation has succeeded, and was not cancelled"
        !state.inputs[0].isCancelled()
        state.registries[0].closed
        executor.inFlight.isEmpty()
        meters.find(GraphQLMetrics.REQUEST).timers().sum { it.count() } == 1
        meters.find(GraphQLMetrics.REQUEST).tag(GraphQLMetrics.OUTCOME_TAG, "SUCCESS").timer().count() == 1

        cleanup:
        Schedulers.resetFactory()
    }

    void "closing the executor while the last payload is delivered adds no other: timeout #timeout"() {
        given:
        start(true, ["spec.incremental-metrics": "true"] + (timeout ? ["graphql.execution.timeout": timeout] : [:]))
        DefaultGraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor) as DefaultGraphQLExecutor
        MeterRegistry meters = embeddedServer.applicationContext.getBean(MeterRegistry)

        when:
        IncrementalExecutionResult result = executor.execute(GraphQLRequest.builder(DEFERRED).incrementalDelivery(true).build())
                .toCompletableFuture().join() as IncrementalExecutionResult
        List<Map> payloads = Flux.from(result.incrementalItemPublisher)
                .doOnNext { executor.close() }
                .collectList().block(Duration.ofSeconds(5))*.toSpecification()

        then:
        payloads.size() == 1
        payloads[0].hasNext == false
        payloads[0].incremental[0].data == [slow: "slow 1", author: [name: "Author a1"]]

        and:
        state.registries[0].closed
        executor.inFlight.isEmpty()
        meters.find(GraphQLMetrics.REQUEST).timers().sum { it.count() } == 1
        meters.find(GraphQLMetrics.REQUEST).tag(GraphQLMetrics.OUTCOME_TAG, "SUCCESS").timer().count() == 1

        where:
        timeout << [null, "30s"]
    }

    void "closing the executor ends the request of an operation whose subscriber is not done with the last payload: #outcome, timeout #timeout"() {
        given:
        start(true, ["spec.incremental-tracing": "true", "spec.incremental-metrics": "true"] + (timeout ? ["graphql.execution.timeout": timeout] : [:]))
        DefaultGraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor) as DefaultGraphQLExecutor
        InMemorySpanExporter spans = embeddedServer.applicationContext.getBean(InMemorySpanExporter)
        MeterRegistry meters = embeddedServer.applicationContext.getBean(MeterRegistry)
        CountDownLatch delivering = new CountDownLatch(1)
        CountDownLatch done = new CountDownLatch(1)

        when:
        IncrementalExecutionResult result = executor.execute(GraphQLRequest.builder(document).incrementalDelivery(true).build())
                .toCompletableFuture().join() as IncrementalExecutionResult
        CompletableFuture<List> payloads = CompletableFuture.supplyAsync {
            Flux.from(result.incrementalItemPublisher)
                    .doOnNext {
                        delivering.countDown()
                        done.await(10, TimeUnit.SECONDS)
                    }
                    .collectList().block(Duration.ofSeconds(15))
        }

        then:
        delivering.await(5, TimeUnit.SECONDS)
        meters.find(GraphQLMetrics.REQUEST).timers().isEmpty()

        when:
        executor.close()

        then: "the request has ended as the last payload says, while the subscriber still has it"
        new PollingConditions(timeout: 5).eventually {
            assert meters.find(GraphQLMetrics.REQUEST).tag(GraphQLMetrics.OUTCOME_TAG, outcome).timer()?.count() == 1
            assert spans.finishedSpanItems.find { it.name == "query" }?.attributes
                    ?.get(io.opentelemetry.api.common.AttributeKey.stringKey("graphql.outcome")) == outcome
        }
        !payloads.done
        state.registries[0].closed

        when:
        done.countDown()

        then: "the subscriber gets no other payload, and the request has ended once"
        payloads.get(5, TimeUnit.SECONDS)*.hasNext() == [false]
        meters.find(GraphQLMetrics.REQUEST).timers().sum { it.count() } == 1
        executor.inFlight.isEmpty()

        cleanup:
        done.countDown()

        where:
        document                                             | timeout | outcome
        DEFERRED                                             | null    | "SUCCESS"
        DEFERRED                                             | "30s"   | "SUCCESS"
        '{ book(id: "1") { title ... @defer { failing } } }' | null    | "INTERNAL_ERROR"
    }

    void "the timeout is one deadline for the operation, though each payload arrives within it of the one before"() {
        given:
        start(true, ["graphql.execution.timeout": "400ms"])
        GraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor)
        // the fragments arrive after about 250ms and 500ms: each within 400ms of the one before,
        // but the second after the deadline of the operation
        String document = '{ book(id: "1") { title ... @defer(label: "a") { a: delayed(ms: 250) } ... @defer(label: "b") { b: delayed(ms: 500) } } }'

        when:
        IncrementalExecutionResult result = executor.execute(GraphQLRequest.builder(document).incrementalDelivery(true).build())
                .toCompletableFuture().join() as IncrementalExecutionResult
        List<Map> payloads = Flux.from(result.incrementalItemPublisher).collectList().block(Duration.ofSeconds(5))*.toSpecification()

        then: 'the first fragment arrives, and the operation then times out'
        payloads.size() == 2
        payloads[0].incremental[0].data == [a: "after 250"]
        payloads[0].hasNext == true
        payloads[1].hasNext == false
        payloads[1].incremental[0].errors[0].message == "The operation did not complete within PT0.4S"
        state.inputs[0].isCancelled()
        state.registries[0].closed
    }

    void "incremental payloads that an interceptor drops are discarded: the execution is cancelled and its registry released"() {
        given:
        start(true, ["spec.incremental-replacing": "true", "spec.incremental-tracing": "true", "spec.incremental-metrics": "true"])
        InMemorySpanExporter spans = embeddedServer.applicationContext.getBean(InMemorySpanExporter)
        MeterRegistry meters = embeddedServer.applicationContext.getBean(MeterRegistry)
        state.release = new CountDownLatch(1)
        DefaultGraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor) as DefaultGraphQLExecutor

        when:
        ExecutionResult result = executor.execute(GraphQLRequest.builder(DEFERRED).incrementalDelivery(true).build())
                .toCompletableFuture().join()

        then:
        !(result instanceof IncrementalExecutionResult)
        result.data == [replaced: true]
        state.inputs[0].isCancelled()
        state.registries[0].closed
        executor.inFlight.isEmpty()

        and: "the operation is instrumented as it ends: one timer sample, and its span finished"
        meters.find(GraphQLMetrics.REQUEST).timers().sum { it.count() } == 1
        spans.finishedSpanItems.count { it.name == "query" } == 1

        cleanup:
        state?.release?.countDown()
    }

    void "an interceptor that replaces the result with an incremental one without payloads discards the execution's payloads"() {
        given:
        start(true, ["spec.incremental-replacing-empty": "true"])
        state.release = new CountDownLatch(1)
        DefaultGraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor) as DefaultGraphQLExecutor

        when:
        ExecutionResult result = executor.execute(GraphQLRequest.builder(DEFERRED).incrementalDelivery(true).build())
                .toCompletableFuture().join()

        then:
        result instanceof IncrementalExecutionResult
        ((IncrementalExecutionResult) result).incrementalItemPublisher == null
        state.inputs[0].isCancelled()
        state.registries[0].closed
        executor.inFlight.isEmpty()

        cleanup:
        state?.release?.countDown()
    }

    void "an execution that gives its payloads after a racing fallback completed the request is discarded"() {
        given:
        start(true, ["spec.incremental-racing": "true"])
        DefaultGraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor) as DefaultGraphQLExecutor
        // the initial result waits for a field, so the fallback completes the request first
        String document = '{ book(id: "1") { a: delayed(ms: 200) ... @defer { b: delayed(ms: 5000) } } }'

        when:
        ExecutionResult result = executor.execute(GraphQLRequest.builder(document).incrementalDelivery(true).build())
                .toCompletableFuture().join()

        then:
        result.data == [fallback: true]

        and: "the execution, which registers its payloads later, is cancelled and its registry released"
        eventually { state.inputs.size() == 1 && state.inputs[0].isCancelled() && state.registries[0].closed && executor.inFlight.isEmpty() }
    }

    void "payloads subscribed after the deadline of the operation end with the timeout at once"() {
        given:
        start(true, ["graphql.execution.timeout": "300ms"])
        state.release = new CountDownLatch(1)
        GraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor)

        when: "the caller holds the initial result past the deadline, then subscribes"
        IncrementalExecutionResult result = executor.execute(GraphQLRequest.builder(DEFERRED).incrementalDelivery(true).build())
                .toCompletableFuture().join() as IncrementalExecutionResult
        Thread.sleep(500)
        long subscribed = System.nanoTime()
        List<Map> payloads = Flux.from(result.incrementalItemPublisher).collectList().block(Duration.ofSeconds(5))*.toSpecification()
        long waitedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - subscribed)

        then:
        payloads.size() == 1
        payloads[0].incremental[0].errors[0].message == "The operation did not complete within PT0.3S"
        waitedMillis < 150

        cleanup:
        state?.release?.countDown()
    }

    void "an operation whose payloads no one subscribes to is cancelled at its deadline, its registry released, and its observations completed"() {
        given:
        start(true, ["graphql.execution.timeout": "300ms", "spec.incremental-tracing": "true", "spec.incremental-metrics": "true"])
        InMemorySpanExporter spans = embeddedServer.applicationContext.getBean(InMemorySpanExporter)
        MeterRegistry meters = embeddedServer.applicationContext.getBean(MeterRegistry)
        DefaultGraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor) as DefaultGraphQLExecutor

        when: "the caller holds the initial result"
        IncrementalExecutionResult result = executor.execute(GraphQLRequest.builder(DEFERRED).incrementalDelivery(true).build())
                .toCompletableFuture().join() as IncrementalExecutionResult

        then: "the request is still in progress"
        !state.inputs[0].isCancelled()
        !state.registries[0].closed

        and: "its deadline ends it, though the caller never subscribes"
        eventually { state.inputs[0].isCancelled() && state.registries[0].closed && executor.inFlight.isEmpty() }

        and: "its timer and its span record the timeout"
        eventually { meters.find(GraphQLMetrics.REQUEST).tag(GraphQLMetrics.OUTCOME_TAG, "TIMEOUT").timer()?.count() == 1 }
        eventually { spans.finishedSpanItems.count { it.name == "query" } == 1 }
        spans.finishedSpanItems.find { it.name == "query" }.attributes.get(io.opentelemetry.api.common.AttributeKey.stringKey("graphql.outcome")) == "TIMEOUT"

        when: "the caller subscribes after all"
        List<Map> payloads = Flux.from(result.incrementalItemPublisher).collectList().block(Duration.ofSeconds(5))*.toSpecification()

        then: "it gets the timeout, at the path of the fragment"
        payloads.size() == 1
        payloads[0].hasNext == false
        payloads[0].incremental[0].path == ["book"]
        payloads[0].incremental[0].errors[0].message == "The operation did not complete within PT0.3S"

        and: "the request is not recorded again"
        meters.find(GraphQLMetrics.REQUEST).timers().sum { it.count() } == 1
        spans.finishedSpanItems.count { it.name == "query" } == 1
    }

    void "payloads delivered before the deadline are not affected by it"() {
        given:
        start(true, ["graphql.execution.timeout": "300ms"])
        DefaultGraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor) as DefaultGraphQLExecutor

        when:
        IncrementalExecutionResult result = executor.execute(GraphQLRequest.builder(DEFERRED).incrementalDelivery(true).build())
                .toCompletableFuture().join() as IncrementalExecutionResult
        List<Map> payloads = Flux.from(result.incrementalItemPublisher).collectList().block(Duration.ofSeconds(5))*.toSpecification()

        then:
        payloads.size() == 1
        payloads[0].incremental[0].data == [slow: "slow 1", author: [name: "Author a1"]]
        executor.inFlight.isEmpty()

        when: "the deadline passes"
        Thread.sleep(500)

        then:
        !state.inputs[0].isCancelled()
    }

    void "a payload ready when the payloads are subscribed after the deadline is not delivered"() {
        given:
        start(true, ["graphql.execution.timeout": "300ms"])
        GraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor)
        String document = '{ book(id: "1") { title ... @defer { a: delayed(ms: 10) } } }'

        when: "the deferred fragment is ready long before the caller subscribes, after the deadline"
        IncrementalExecutionResult result = executor.execute(GraphQLRequest.builder(document).incrementalDelivery(true).build())
                .toCompletableFuture().join() as IncrementalExecutionResult
        Thread.sleep(500)
        List<Map> payloads = Flux.from(result.incrementalItemPublisher).collectList().block(Duration.ofSeconds(5))*.toSpecification()

        then: "only the timeout is delivered, the execution is cancelled and its registry released"
        payloads.size() == 1
        payloads[0].hasNext == false
        payloads[0].incremental[0].errors[0].message == "The operation did not complete within PT0.3S"
        state.inputs[0].isCancelled()
        eventually { state.registries[0].closed }
    }

    void "payloads of an interceptor's own, which never subscribe to the execution's, discard them once they end"() {
        given:
        start(true, ["spec.incremental-replacing-independent": "true"])
        state.release = new CountDownLatch(1)
        DefaultGraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor) as DefaultGraphQLExecutor

        when:
        IncrementalExecutionResult result = executor.execute(GraphQLRequest.builder(DEFERRED).incrementalDelivery(true).build())
                .toCompletableFuture().join() as IncrementalExecutionResult

        then: "the execution's payloads are kept while the interceptor's may still subscribe to them"
        !state.inputs[0].isCancelled()

        when:
        List<Object> payloads = Flux.from(result.incrementalItemPublisher).collectList().block(Duration.ofSeconds(5))

        then: "once the interceptor's payloads end, the execution is cancelled and its registry released"
        payloads.isEmpty()
        state.inputs[0].isCancelled()
        eventually { state.registries[0].closed && executor.inFlight.isEmpty() }

        cleanup:
        state?.release?.countDown()
    }

    void "payloads of an interceptor's own give the request its outcome, not those of the execution that end meanwhile: #end"() {
        given:
        start(true, ["spec.incremental-replacing-independent": "true", "spec.incremental-tracing": "true", "spec.incremental-metrics": "true",
                "graphql.execution.timeout": timeout])
        InMemorySpanExporter spans = embeddedServer.applicationContext.getBean(InMemorySpanExporter)
        MeterRegistry meters = embeddedServer.applicationContext.getBean(MeterRegistry)
        state.release = new CountDownLatch(1)
        DefaultGraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor) as DefaultGraphQLExecutor

        and: "all that the deadline runs, whose last step is the one that could complete the observations"
        CountDownLatch expired = new CountDownLatch(1)
        TimeoutSweeper sweeper = executor.timeoutSweeper()
        Executor completer = sweeper.completer
        sweeper.completer = { Runnable task ->
            completer.execute {
                try {
                    task.run()
                } finally {
                    expired.countDown()
                }
            }
        } as Executor

        when: "the caller holds the initial result while the execution's payloads end"
        IncrementalExecutionResult result = executor.execute(GraphQLRequest.builder(DEFERRED).incrementalDelivery(true).build())
                .toCompletableFuture().join() as IncrementalExecutionResult
        if (end == "the executor closes") {
            // waits for the payloads to be ended
            executor.close()
        } else {
            assert expired.await(5, TimeUnit.SECONDS)
        }

        then:
        state.inputs[0].isCancelled()
        state.registries[0].closed
        executor.inFlight.isEmpty()
        meters.find(GraphQLMetrics.REQUEST).timers().isEmpty()
        !spans.finishedSpanItems.any { it.name == "query" }

        when: "it subscribes to the interceptor's"
        List<Object> payloads = Flux.from(result.incrementalItemPublisher).collectList().block(Duration.ofSeconds(5))

        then: "the request succeeds, and is recorded so once"
        payloads.isEmpty()
        meters.find(GraphQLMetrics.REQUEST).timers().sum { it.count() } == 1
        meters.find(GraphQLMetrics.REQUEST).tag(GraphQLMetrics.OUTCOME_TAG, "SUCCESS").timer().count() == 1
        spans.finishedSpanItems.findAll { it.name == "query" }*.attributes*.get(io.opentelemetry.api.common.AttributeKey.stringKey("graphql.outcome")) == ["SUCCESS"]

        cleanup:
        state?.release?.countDown()

        where:
        end                   | timeout
        "the deadline passes" | "300ms"
        "the executor closes" | "30s"
    }

    void "closing the executor cancels active incremental operations"() {
        given:
        start()
        state.release = new CountDownLatch(1)
        GraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor)
        IncrementalExecutionResult result = (IncrementalExecutionResult) executor.execute(
                GraphQLRequest.builder(DEFERRED).incrementalDelivery(true).build())
                .toCompletableFuture().join()
        def received = new CopyOnWriteArrayList<DelayedIncrementalPartialResult>()
        CountDownLatch completed = new CountDownLatch(1)
        Flux.from(result.getIncrementalItemPublisher()).subscribe(received::add, {}, completed::countDown)

        when:
        assert eventually { state.slowCalls.get() == 1 }
        ((DefaultGraphQLExecutor) executor).close()

        then: "the subscriber, which does not cancel, is told why the payloads end"
        state.inputs.size() == 1
        state.inputs[0].isCancelled()
        state.registries[0].closed
        executor.inFlight.isEmpty()
        completed.await(5, TimeUnit.SECONDS)
        received.size() == 1
        !received[0].hasNext()
        received[0].incremental[0].errors*.errorType == [GraphQLErrorType.UNAVAILABLE]

        cleanup:
        state?.release?.countDown()
    }

    void "closing the executor cancels a subscription's source and releases its registry, though the caller does not cancel: demand #demand"() {
        given:
        start()
        DefaultGraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor) as DefaultGraphQLExecutor
        CompletableFuture<ExecutionResult> stage = executor.execute(GraphQLRequest.builder("subscription { ticks }").build()).toCompletableFuture()
        state.ticks.complete(Flux.<Integer>never().doOnCancel { state.ticksCancelled = true })
        def received = new CopyOnWriteArrayList<ExecutionResult>()
        CountDownLatch completed = new CountDownLatch(1)
        int requested = demand
        def subscriber = new BaseSubscriber<ExecutionResult>() {
            @Override
            protected void hookOnSubscribe(Subscription subscription) {
                if (requested > 0) {
                    request(requested)
                }
            }

            @Override
            protected void hookOnNext(ExecutionResult event) {
                received.add(event)
            }

            @Override
            protected void hookOnComplete() {
                completed.countDown()
            }
        }
        (stage.get(10, TimeUnit.SECONDS).data as Publisher<ExecutionResult>).subscribe(subscriber)

        when:
        executor.close()

        then:
        state.ticksCancelled
        state.inputs[0].isCancelled()
        state.registries[0].closed
        executor.inFlight.isEmpty()

        when: "the subscriber asks for more, if it had not"
        subscriber.request(1)

        then: "it is told why the events end"
        completed.await(5, TimeUnit.SECONDS)
        received.size() == 1
        received[0].errors*.errorType == [GraphQLErrorType.UNAVAILABLE]

        where:
        demand << [0, 1]
    }

    void "a subscriber that blocks as the executor closes keeps neither another subscriber nor a request in progress from being ended"() {
        given: "a request in progress, and two subscribers that each wait for the other, and for that request, to end"
        start(true, ["graphql.execution.timeout": "30s"])
        DefaultGraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor) as DefaultGraphQLExecutor
        state.ticks.complete(Flux.<Integer>never())
        CyclicBarrier told = new CyclicBarrier(2)
        def received = new CopyOnWriteArrayList<ExecutionResult>()
        def released = new CopyOnWriteArrayList<Boolean>()
        def failures = new CopyOnWriteArrayList<Throwable>()
        CountDownLatch completed = new CountDownLatch(2)
        List<Publisher<ExecutionResult>> events = (1..2).collect {
            executor.execute(GraphQLRequest.builder("subscription { ticks }").build())
                    .toCompletableFuture().get(10, TimeUnit.SECONDS).data as Publisher<ExecutionResult>
        }
        state.release = new CountDownLatch(1)
        CompletableFuture<ExecutionResult> running = executor.execute(GraphQLRequest.builder('{ book(id: "1") { slow } }').build()).toCompletableFuture()
        assert eventually { state.slowCalls.get() == 1 }
        events.each {
            Flux.from(it).subscribe({ ExecutionResult event ->
                try {
                    told.await(5, TimeUnit.SECONDS)
                    released.add(state.registries[0].closed && state.registries[1].closed)
                    running.get(5, TimeUnit.SECONDS)
                    received.add(event)
                } catch (Throwable e) {
                    failures.add(e)
                }
            }, failures::add, completed::countDown)
        }

        when:
        executor.close()

        then: "each is told, once its own registry is released"
        completed.await(15, TimeUnit.SECONDS)
        failures.isEmpty()
        received*.errors.flatten()*.errorType == [GraphQLErrorType.UNAVAILABLE] * 2
        released == [true, true]
        running.get().errors*.errorType == [GraphQLErrorType.UNAVAILABLE]

        cleanup:
        state?.release?.countDown()
    }

    void "closing the executor completes the observations of an operation whose payloads no one receives: #description"() {
        given:
        start(true, ["spec.incremental-tracing": "true", "spec.incremental-metrics": "true"])
        InMemorySpanExporter spans = embeddedServer.applicationContext.getBean(InMemorySpanExporter)
        MeterRegistry meters = embeddedServer.applicationContext.getBean(MeterRegistry)
        state.release = new CountDownLatch(1)
        DefaultGraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor) as DefaultGraphQLExecutor
        IncrementalExecutionResult result = executor.execute(GraphQLRequest.builder(DEFERRED).incrementalDelivery(true).build())
                .toCompletableFuture().join() as IncrementalExecutionResult
        if (subscribe) {
            Flux.from(result.incrementalItemPublisher).subscribe(new BaseSubscriber<Object>() {
                @Override
                protected void hookOnSubscribe(Subscription subscription) {
                    // asks for nothing
                }
            })
        }

        when:
        executor.close()

        then:
        state.registries[0].closed
        meters.find(GraphQLMetrics.REQUEST).timers().sum { it.count() } == 1
        meters.find(GraphQLMetrics.REQUEST).tag(GraphQLMetrics.OUTCOME_TAG, "CANCELLED").timer().count() == 1
        spans.finishedSpanItems.count { it.name == "query" } == 1

        cleanup:
        state?.release?.countDown()

        where:
        description                     | subscribe
        "no one subscribed"             | false
        "the subscriber asks for none"  | true
    }

    void "closing the executor ends events and payloads that no one has subscribed to, and tells one who subscribes later: #document"() {
        given:
        start(true, timeout ? ["graphql.execution.timeout": timeout] : [:])
        DefaultGraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor) as DefaultGraphQLExecutor
        AtomicInteger subscriptions = new AtomicInteger()
        state.ticks.complete(Flux.defer {
            subscriptions.incrementAndGet()
            Flux.<Integer>never().doOnCancel { state.ticksCancelled = true }
        })
        ExecutionResult result = executor.execute(GraphQLRequest.builder(document).incrementalDelivery(true).build())
                .toCompletableFuture().get(10, TimeUnit.SECONDS)

        when:
        executor.close()

        then:
        state.inputs[0].isCancelled()
        state.registries[0].closed
        executor.inFlight.isEmpty()

        when:
        Publisher<?> publisher = result instanceof IncrementalExecutionResult ? result.incrementalItemPublisher : result.data as Publisher<?>
        List<Object> received = Flux.from(publisher).collectList().block(Duration.ofSeconds(5))
        def errors = received[0] instanceof DelayedIncrementalPartialResult ? received[0].incremental[0].errors : received[0].errors

        then:
        received.size() == 1
        errors*.errorType == [GraphQLErrorType.UNAVAILABLE]
        state.ticksCancelled == (subscriptions.get() == 1)
        subscriptions.get() <= 1

        where:
        document                 | timeout
        DEFERRED                 | null
        DEFERRED                 | "30s"
        "subscription { ticks }" | null
        "subscription { ticks }" | "30s"
    }

    void "IncrementalResults.stream handles a null incremental publisher"() {
        given:
        IncrementalExecutionResult result = Stub(IncrementalExecutionResult) {
            getIncrementalItemPublisher() >> null
            toSpecification() >> [data: [hello: "world"], hasNext: false]
        }

        expect:
        IncrementalResults.stream(result, IncrementalExecutionResult::toSpecification,
                DelayedIncrementalPartialResult::toSpecification).collectList().block() == [
                [data: [hello: "world"], hasNext: false]
        ]
    }

    void "GraphQLErrorMapper masks errors inside StreamPayload as well as DeferPayload"() {
        given:
        def errorMapper = new GraphQLErrorMapper([], null, [], new GraphQLExecutionConfiguration.ErrorsConfiguration(), null)
        def fetchError = new ExceptionWhileDataFetching(
                ResultPath.parse("/books/0"),
                new IllegalStateException("secret"),
                new SourceLocation(1, 1))
        def deferPayload = DeferPayload.newDeferredItem().path(["book"]).errors([fetchError]).build()
        def streamPayload = StreamPayload.newStreamedItem().path(["books", 0]).errors([fetchError]).build()
        def partial = DelayedIncrementalPartialResultImpl.newIncrementalExecutionResult()
                .incrementalItems([deferPayload, streamPayload])
                .hasNext(false)
                .build()

        when:
        DelayedIncrementalPartialResult mapped = errorMapper.mapErrors(partial, null)

        then:
        mapped.incremental.size() == 2
        mapped.incremental[0] instanceof DeferPayload
        mapped.incremental[1] instanceof StreamPayload
        mapped.incremental[0].errors[0].message == "Internal server error"
        mapped.incremental[1].errors[0].message == "Internal server error"
    }

    void "code-extension fills the missing codes of the errors of deferred and streamed payloads, and keeps those of a resolver"() {
        given:
        def errors = new GraphQLExecutionConfiguration.ErrorsConfiguration()
        errors.codeExtension = true
        GraphQLExceptionResolver resolver = { Throwable exception, graphql.GraphQLError error ->
            exception instanceof IllegalArgumentException
                    ? graphql.GraphqlErrorBuilder.newError().message("coded").extensions([code: "MY_DOMAIN_CODE"]).build()
                    : null
        }
        def errorMapper = new GraphQLErrorMapper([], null, [resolver], errors, null)
        def failures = [new IllegalStateException("secret"), new IllegalArgumentException("coded")].collect {
            new ExceptionWhileDataFetching(ResultPath.parse("/books/0"), it, new SourceLocation(1, 1))
        }
        def partial = DelayedIncrementalPartialResultImpl.newIncrementalExecutionResult()
                .incrementalItems([
                        DeferPayload.newDeferredItem().path(["book"]).errors(failures).build(),
                        StreamPayload.newStreamedItem().path(["books", 0]).errors(failures).build(),
                ])
                .hasNext(false)
                .build()

        when:
        DelayedIncrementalPartialResult mapped = errorMapper.mapErrors(partial, null)

        then:
        mapped.incremental[0] instanceof DeferPayload
        mapped.incremental[0].errors*.extensions*.code == ["INTERNAL_ERROR", "MY_DOMAIN_CODE"]
        mapped.incremental[1] instanceof StreamPayload
        mapped.incremental[1].errors*.extensions*.code == ["INTERNAL_ERROR", "MY_DOMAIN_CODE"]
    }

    void "the error of a deferred fragment has a code in the response with code-extension"() {
        given:
        start(true, ["graphql.execution.errors.code-extension": "true"])

        when:
        List<Map> parts = parts(new String(post([query: '{ book(id: "1") { title ... @defer { failing } } }'], DEFER_ACCEPT).body(), StandardCharsets.UTF_8))

        then:
        parts[1].incremental[0].errors[0].extensions.code == "INTERNAL_ERROR"
    }

    void "the request timer and the operation span of an operation that defers fragments end once its last payload is delivered"() {
        given:
        start(true, ["spec.incremental-tracing": "true", "spec.incremental-metrics": "true"])
        InMemorySpanExporter spans = embeddedServer.applicationContext.getBean(InMemorySpanExporter)
        MeterRegistry meters = embeddedServer.applicationContext.getBean(MeterRegistry)
        state.release = new CountDownLatch(1)
        GraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor)

        when: "the initial result is delivered"
        IncrementalExecutionResult result = executor.execute(GraphQLRequest.builder(DEFERRED).incrementalDelivery(true).build())
                .toCompletableFuture().join() as IncrementalExecutionResult

        then: "the request has not ended"
        meters.find(GraphQLMetrics.REQUEST).timers().isEmpty()
        !spans.finishedSpanItems.any { it.name == "query" }

        when: "its last payload is delivered"
        state.release.countDown()
        List<Map> payloads = Flux.from(result.incrementalItemPublisher).collectList().block(Duration.ofSeconds(5))*.toSpecification()

        then:
        payloads.last().hasNext == false
        meters.find(GraphQLMetrics.REQUEST).tag(GraphQLMetrics.OUTCOME_TAG, "SUCCESS").timer().count() == 1
        spans.finishedSpanItems.find { it.name == "query" }.attributes.get(io.opentelemetry.api.common.AttributeKey.stringKey("graphql.outcome")) == "SUCCESS"
    }

    void "the outcome of an operation that defers fragments counts the errors of its payloads"() {
        given:
        start(true, ["spec.incremental-metrics": "true"] + properties)
        MeterRegistry meters = embeddedServer.applicationContext.getBean(MeterRegistry)
        GraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor)
        state.release = new CountDownLatch(1)

        when:
        IncrementalExecutionResult result = executor.execute(GraphQLRequest.builder(document).incrementalDelivery(true).build())
                .toCompletableFuture().join() as IncrementalExecutionResult
        List<Map> payloads = Flux.from(result.incrementalItemPublisher).collectList().block(Duration.ofSeconds(5))*.toSpecification()

        then: "the initial result is clean, and a payload has errors"
        result.errors.isEmpty()
        payloads.last().incremental[0].errors.size() == 1
        meters.find(GraphQLMetrics.REQUEST).timers().sum { it.count() } == 1
        meters.find(GraphQLMetrics.REQUEST).tag(GraphQLMetrics.OUTCOME_TAG, outcome).timer().count() == 1

        cleanup:
        state?.release?.countDown()

        where:
        document                                             | properties                              | outcome
        '{ book(id: "1") { title ... @defer { failing } } }' | [:]                                     | "INTERNAL_ERROR"
        DEFERRED                                             | ["graphql.execution.timeout": "200ms"]  | "TIMEOUT"
        DEFERRED                                             | ["graphql.execution.field-timeouts.Book.slow": "200ms"] | "REQUEST_ERROR"
    }

    void "the last payload that the caller gets gives the request its outcome, when #end and an interceptor makes it a #change"() {
        given:
        start(true, ["spec.incremental-last-payload": change, "spec.incremental-tracing": "true", "spec.incremental-metrics": "true",
                "graphql.execution.timeout": timeout])
        InMemorySpanExporter spans = embeddedServer.applicationContext.getBean(InMemorySpanExporter)
        MeterRegistry meters = embeddedServer.applicationContext.getBean(MeterRegistry)
        DefaultGraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor) as DefaultGraphQLExecutor
        state.release = new CountDownLatch(1)

        when:
        IncrementalExecutionResult result = executor.execute(GraphQLRequest.builder(DEFERRED).incrementalDelivery(true).build())
                .toCompletableFuture().join() as IncrementalExecutionResult
        CompletableFuture<List<DelayedIncrementalPartialResult>> payloads = Flux.from(result.incrementalItemPublisher).collectList().toFuture()
        if (end == "the executor closes") {
            assert eventually { state.slowCalls.get() == 1 }
            executor.close()
        }

        then:
        payloads.get(20, TimeUnit.SECONDS)*.hasNext() == [false]
        payloads.get()[0].incremental[0].errors*.message == messages
        meters.find(GraphQLMetrics.REQUEST).timers().sum { it.count() } == 1
        meters.find(GraphQLMetrics.REQUEST).tag(GraphQLMetrics.OUTCOME_TAG, outcome).timer()?.count() == 1
        spans.finishedSpanItems.findAll { it.name == "query" }*.attributes*.get(io.opentelemetry.api.common.AttributeKey.stringKey("graphql.outcome")) == [outcome]

        cleanup:
        state?.release?.countDown()

        where:
        end                   | timeout | change       || messages      | outcome
        "the deadline passes" | "2s"    | "fallback"   || []            | "SUCCESS"
        "the deadline passes" | "2s"    | "rewording"  || ["Try again"] | "TIMEOUT"
        "the executor closes" | "30s"   | "fallback"   || []            | "SUCCESS"
        "the executor closes" | "30s"   | "rewording"  || ["Try again"] | "CANCELLED"
    }

    void "cancelling the payloads of an operation that defers fragments ends its request as cancelled"() {
        given:
        start(true, ["spec.incremental-metrics": "true"])
        MeterRegistry meters = embeddedServer.applicationContext.getBean(MeterRegistry)
        GraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor)
        state.release = new CountDownLatch(1)
        IncrementalExecutionResult result = executor.execute(GraphQLRequest.builder(DEFERRED).incrementalDelivery(true).build())
                .toCompletableFuture().join() as IncrementalExecutionResult

        when:
        Flux.from(result.incrementalItemPublisher).subscribe(new BaseSubscriber<Object>() {
            @Override
            protected void hookOnSubscribe(Subscription subscription) {
                cancel()
            }
        })

        then:
        meters.find(GraphQLMetrics.REQUEST).tag(GraphQLMetrics.OUTCOME_TAG, "CANCELLED").timer().count() == 1
        eventually { state.inputs[0].isCancelled() && state.registries[0].closed }

        cleanup:
        state?.release?.countDown()
    }

    void "a subscription whose result an interceptor replaces with a plain result is cancelled and its registry released"() {
        given:
        start(true, ["spec.incremental-replacing": "true"])
        DefaultGraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor) as DefaultGraphQLExecutor
        CompletableFuture<ExecutionResult> stage = executor.execute(GraphQLRequest.builder("subscription { ticks }").build()).toCompletableFuture()

        when: "the execution gives its events, which the interceptor drops"
        state.ticks.complete(Flux.<Integer>never().doOnCancel { state.ticksCancelled = true })
        ExecutionResult result = stage.get(10, TimeUnit.SECONDS)

        then: "no one subscribes to the events: they are cancelled, and the registry released"
        result.data == [replaced: true]
        eventually { state.inputs[0].isCancelled() && state.ticksCancelled && state.registries[0].closed && executor.inFlight.isEmpty() }
    }

    void "a subscription whose first event an interceptor takes as a plain result is subscribed to once"() {
        given:
        start(true, ["spec.incremental-taking-first": "true"])
        DefaultGraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor) as DefaultGraphQLExecutor
        CompletableFuture<ExecutionResult> stage = executor.execute(GraphQLRequest.builder("subscription { ticks }").build()).toCompletableFuture()
        AtomicInteger subscriptions = new AtomicInteger()

        when: "the interceptor subscribes to the events, takes the first and cancels them"
        state.ticks.complete(Flux.defer {
            subscriptions.incrementAndGet()
            Flux.just(1).concatWith(Flux.<Integer>never())
        })
        ExecutionResult result = stage.get(10, TimeUnit.SECONDS)

        then: "the request completing does not subscribe to them again, and the registry is released"
        result.data == [first: [ticks: 1]]
        eventually { state.registries[0].closed && executor.inFlight.isEmpty() }
        subscriptions.get() == 1
    }

    void "a subscription whose result is cancelled the moment its execution finishes is cancelled and its registry released"() {
        given:
        start(true, ["spec.incremental-cancelling": "true"])
        DefaultGraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor) as DefaultGraphQLExecutor
        state.stage = executor.execute(GraphQLRequest.builder("subscription { ticks }").build()).toCompletableFuture()

        when: "the execution finishes, and a resolver cancels the result as its errors are mapped"
        state.ticks.complete(Flux.<Integer>never().doOnCancel { state.ticksCancelled = true })

        then: "the events, which no one receives, are cancelled, and the registry released"
        state.stage.isCancelled()
        state.inputs[0].isCancelled()
        state.ticksCancelled
        state.registries[0].closed
        executor.inFlight.isEmpty()
    }

    void "a subscription of a request that accepts incremental delivery, cancelled as its errors are mapped, is subscribed to once to discard it"() {
        given:
        start(true, ["spec.incremental-cancelling": "true"])
        DefaultGraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor) as DefaultGraphQLExecutor
        state.stage = executor.execute(GraphQLRequest.builder("subscription { ticks }").incrementalDelivery(true).build()).toCompletableFuture()
        AtomicInteger subscriptions = new AtomicInteger()

        when: "the execution finishes, and a resolver cancels the result as its errors are mapped"
        state.ticks.complete(Flux.defer {
            subscriptions.incrementAndGet()
            Flux.<Integer>never().doOnCancel { state.ticksCancelled = true }
        })

        then: "the events, which no one receives, are subscribed to and cancelled once, and the registry released"
        state.stage.isCancelled()
        eventually { state.ticksCancelled && state.registries[0].closed && executor.inFlight.isEmpty() }
        subscriptions.get() == 1
    }

    void "a subscription cancelled as its execution finishes, whose result an interceptor still gives, is subscribed to once to discard it"() {
        given:
        start(true, ["spec.incremental-late": "true"])
        DefaultGraphQLExecutor executor = embeddedServer.applicationContext.getBean(GraphQLExecutor) as DefaultGraphQLExecutor
        state.stage = executor.execute(GraphQLRequest.builder("subscription { ticks }").build()).toCompletableFuture()
        AtomicInteger subscriptions = new AtomicInteger()

        when:
        state.ticks.complete(Flux.defer {
            subscriptions.incrementAndGet()
            Flux.<Integer>never().doOnCancel { state.ticksCancelled = true }
        })

        then:
        state.stage.isCancelled()
        eventually { state.lateResults.get() == 1 && state.ticksCancelled && state.registries[0].closed && executor.inFlight.isEmpty() }
        subscriptions.get() == 1
    }

    private void start(boolean enabled = true, Map<String, Object> properties = [:]) {
        embeddedServer = ApplicationContext.run(EmbeddedServer, [
                "spec.incremental"                    : "true",
                "graphql.execution.incremental.enabled": enabled,
        ] + properties)
        httpClient = embeddedServer.applicationContext.createBean(HttpClient, embeddedServer.URL)
        state = embeddedServer.applicationContext.getBean(IncrementalDeliveryFactory.IncrementalState)
    }

    private HttpResponse<byte[]> post(Object body, String accept) {
        httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", body).header(HttpHeaders.ACCEPT, accept), byte[])
    }

    private Map json(HttpResponse<byte[]> response) {
        embeddedServer.applicationContext.getBean(JsonMapper).readValue(response.body(), Map)
    }

    /**
     * Reads the parts of a multipart/mixed stream with the boundary "-" as a line-based MIME
     * reader does: a line counts only once its CRLF has arrived, and a part only once the
     * delimiter line after it is complete.
     */
    private List<Map> linesReadParts(String received) {
        JsonMapper mapper = embeddedServer.applicationContext.getBean(JsonMapper)
        List<String> lines = received.split("\r\n", -1) as List<String>
        lines = lines.subList(0, lines.size() - 1) // the last element is not terminated by a CRLF
        List<Map> parts = []
        List<String> body = null
        boolean headers = false
        for (String line : lines) {
            if (line == "---" || line == "-----") {
                if (body != null) {
                    parts << mapper.readValue(body.join("\r\n"), Map)
                }
                body = []
                headers = true
            } else if (body != null && headers) {
                headers = !line.isEmpty()
            } else if (body != null) {
                body << line
            }
        }
        parts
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

    /**
     * A scheduler that runs a task without a delay at once, on the thread that schedules it, and
     * whose delayed tasks never run.
     */
    static class DueTimers extends FrozenTimers {
        @Override
        Disposable schedule(Runnable task, long delay, TimeUnit unit) {
            if (delay <= 0) {
                task.run()
            }
            Disposables.single()
        }
    }

    /**
     * A scheduler whose delayed tasks never run.
     */
    static class FrozenTimers implements Scheduler {
        @Override
        Disposable schedule(Runnable task) {
            Thread.startVirtualThread(task)
            Disposables.single()
        }

        @Override
        Disposable schedule(Runnable task, long delay, TimeUnit unit) {
            Disposables.single()
        }

        @Override
        Scheduler.Worker createWorker() {
            Scheduler scheduler = this
            new Scheduler.Worker() {
                private final Disposable.Composite tasks = Disposables.composite()

                @Override
                Disposable schedule(Runnable task) {
                    scheduler.schedule(task)
                }

                @Override
                Disposable schedule(Runnable task, long delay, TimeUnit unit) {
                    scheduler.schedule(task, delay, unit)
                }

                @Override
                void dispose() {
                    tasks.dispose()
                }

                @Override
                boolean isDisposed() {
                    tasks.isDisposed()
                }
            }
        }
    }
}
