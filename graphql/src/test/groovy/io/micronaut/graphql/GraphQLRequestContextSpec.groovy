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

import graphql.ErrorType
import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQLContext
import graphql.GraphQLError
import graphql.execution.CoercedVariables
import graphql.language.Value
import graphql.schema.Coercing
import graphql.schema.DataFetcher
import graphql.schema.DataFetchingEnvironment
import graphql.schema.GraphQLScalarType
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Primary
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.annotation.NonBlocking
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.core.propagation.PropagatedContextElement
import io.micronaut.core.type.Argument
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Source
import io.micronaut.graphql.annotation.Subscription
import io.micronaut.graphql.binding.RuntimeWiringConfigurer
import io.micronaut.graphql.binding.TypeDefinitionRegistryConfigurer
import io.micronaut.graphql.persisted.PersistedDocumentStore
import io.micronaut.graphql.security.GraphQLRolesResolver
import io.micronaut.graphql.ws.CompleteMessage
import io.micronaut.graphql.ws.ConnectionInitMessage
import io.micronaut.graphql.ws.GraphQLWsClient
import io.micronaut.graphql.ws.GraphQLWsConnectionInterceptor
import io.micronaut.graphql.ws.SubscribeMessage
import io.micronaut.http.HttpRequest
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.client.HttpClient
import io.micronaut.http.context.ServerRequestContext
import io.micronaut.json.JsonMapper
import io.micronaut.runtime.http.scope.RequestScope
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.websocket.WebSocketClient
import io.micronaut.websocket.WebSocketSession
import jakarta.annotation.security.RolesAllowed
import jakarta.inject.Singleton
import org.dataloader.BatchLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderRegistry
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux
import reactor.core.publisher.FluxSink
import reactor.core.publisher.Hooks
import reactor.core.publisher.Mono
import reactor.core.scheduler.Schedulers
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.function.Supplier

/**
 * An operation runs in the context of its request, whatever thread it continues on: the one that
 * read the end of the body, or one that completed a value that the operation waited for.
 */
class GraphQLRequestContextSpec extends Specification {

    static final String SPEC = "GraphQLRequestContextSpec"
    static final String FIELDS = "{ fetched resolved inline reactive published intercepted }"
    static final String DEFERRED = "{ fetched ... @defer { deferred: fetched failing writtenLater } }"
    static final String DEFERRED_PENDING = "{ fetched ... @defer { pending } }"
    static final Map<String, Object> INCREMENTAL = ["graphql.execution.incremental.enabled": true]
    /**
     * What a client that gets the results of an operation that defers fragments accepts.
     */
    static final List<String> INCREMENTAL_ACCEPT = ["multipart/mixed, application/json", "text/event-stream", "application/json, text/event-stream;q=0.5"]
    static volatile CompletableFuture<Boolean> PENDING = new CompletableFuture<>()
    static volatile CompletableFuture<String> CANCELLED = new CompletableFuture<>()
    static final List<String> CHECKED = new CopyOnWriteArrayList<>()

    @AutoCleanup
    EmbeddedServer server

    def setup() {
        PENDING = new CompletableFuture<>()
        CANCELLED = new CompletableFuture<>()
        CHECKED.clear()
    }

    def cleanup() {
        // as Micronaut Reactor does for the applications of the other specs
        Hooks.enableAutomaticContextPropagation()
    }

    void "a JSON request whose body arrives after its headers runs in the context of the request, with #properties"() {
        given:
        start(properties)

        when:
        def response = connect().withCloseable { it.sendInParts("/graphql?n=1", json(FIELDS)) }

        then:
        response == [data: seenBy("/graphql?n=1")]

        where:
        properties << [[:], ["graphql.execution.timeout": "30s"]]
    }

    void "a multipart request whose body arrives after its headers runs in the context of the request, with #properties"() {
        given:
        start(properties)

        when:
        def response = connect().withCloseable { it.sendInParts("/graphql?n=1", multipart(FIELDS)) }

        then:
        response == [data: seenBy("/graphql?n=1")]

        where:
        properties << [[:], ["graphql.execution.timeout": "30s"]]
    }

    void "a request-scoped data loader registry serves a #type request whose body arrives after its headers"() {
        given:
        start(["context.registry": true])

        when:
        def response = connect().withCloseable { it.sendInParts("/graphql?n=1", body) }

        then:
        response == [data: [loaded: "/graphql?n=1"]]

        where:
        type        | body
        "JSON"      | json("{ loaded }")
        "multipart" | multipart("{ loaded }")
    }

    void "the requests of one connection run each in their own context"() {
        given:
        start(["context.registry": true])

        when:
        def responses = connect().withCloseable { connection ->
            [connection.send("/graphql?n=1", json("{ fetched loaded }")),
             connection.sendInParts("/graphql?n=2", json("{ fetched loaded }")),
             connection.sendInParts("/graphql?n=3", multipart("{ fetched loaded }")),
             connection.send("/graphql?n=4", json("{ fetched loaded }"))]
        }

        then:
        responses == (1..4).collect { [data: [fetched: "/graphql?n=" + it, loaded: "/graphql?n=" + it]] }
    }

    void "an operation of a batch runs in the context of the request after one that completed on another thread"() {
        given:
        start()

        when:
        def response = connect().withCloseable {
            it.send("/graphql?n=1", new Body("application/json", '[{"query":"{ later }"},{"query":"' + FIELDS + '"}]'))
        }

        then:
        response == [[data: [later: "later"]], [data: seenBy("/graphql?n=1")]]
    }

    void "an exception of a data fetcher that failed on another thread is resolved in the context of the request"() {
        given:
        start()

        when:
        def response = connect().withCloseable { it.send("/graphql?n=1", json("{ failing }")) }

        then:
        response.data == [failing: null]
        response.errors*.message == ["/graphql?n=1"]
    }

    void "a request runs in its context when #description"() {
        given:
        start(properties)

        when:
        def response = connect().withCloseable { it.send("/graphql?n=1", json(FIELDS)) }

        then:
        response == [data: seenBy("/graphql?n=1")]

        where:
        description                                                            | properties
        "an interceptor proceeds on another thread"                            | ["context.interceptor": "async"]
        "an interceptor proceeds on a thread in the context of another request" | ["context.interceptor": "foreign"]
        "a customizer gives the input on another thread"                       | ["context.customizer": "async"]
    }

    void "an element that an interceptor adds to the context is kept when it proceeds on #description"() {
        given:
        start(["context.interceptor": interceptor])

        when:
        def response = connect().withCloseable { it.send("/graphql?n=1", json("{ fetched added }")) }

        then:
        response == [data: [fetched: "/graphql?n=1", added: "added"]]

        where:
        description      | interceptor
        "its own thread" | "adding"
        "another thread" | "adding-async"
    }

    void "a request-scoped data loader registry dispatches after a data fetcher that completed on another thread"() {
        given:
        start(["context.registry": true])

        when:
        def response = connect().withCloseable { it.send("/graphql?n=1", json("{ parent { loaded } }")) }

        then:
        response == [data: [parent: [loaded: "loaded"]]]
    }

    void "the context that an interceptor replaces its own with is kept when it proceeds on its own thread"() {
        given:
        start(["context.interceptor": "replacing"])

        when:
        def response = connect().withCloseable { it.send("/graphql?n=1", json("{ fetched added }")) }

        then:
        response == [data: [fetched: "none", added: "added"]]
    }

    void "the response is written in the context of the request when an interceptor gives the result of #type on another thread"() {
        given:
        start(["context.interceptor": "result", "context.serializer": true])

        when:
        connect().withCloseable { it.send("/graphql?n=1", body) }

        then:
        server.applicationContext.getBean(RecordingSerializer).seen as Set == ["/graphql?n=1"] as Set

        where:
        type                  | body
        "a request"           | json("{ fetched }")
        "a batch"             | new Body("application/json", '[{"query":"{ fetched }"},{"query":"{ fetched }"}]')
        "a multipart request" | multipart("{ fetched }")
    }

    void "an exception of an event that another thread gives is resolved in the context of the request"() {
        given:
        start()
        GraphQLRequest request = GraphQLRequest.builder("subscription { events { failing } }").build()

        when:
        ExecutionResult result = ServerRequestContext.with(HttpRequest.GET("/graphql?n=1"), {
            server.applicationContext.getBean(GraphQLExecutor).execute(request).toCompletableFuture().get(10, TimeUnit.SECONDS)
        } as Supplier<ExecutionResult>)
        ExecutionResult event = Mono.from(result.<Publisher<ExecutionResult>> getData()).block(Duration.ofSeconds(10))

        then:
        event.errors*.message == ["/graphql?n=1"]
    }

    void "#description that a request waits for when it times out is cancelled in the context of the request"() {
        given:
        start(["graphql.execution.timeout": "300ms"] + properties)

        when:
        def response = connect().withCloseable { it.send("/graphql?n=1", json(document)) }

        then:
        response.errors[0].extensions.classification == "TIMEOUT"
        CANCELLED.get(10, TimeUnit.SECONDS) == "/graphql?n=1"

        where:
        description      | document      | properties
        "a data fetcher" | "{ pending }" | [:]
        "an interceptor" | "{ fetched }" | ["context.interceptor": "pending"]
        "a customizer"   | "{ fetched }" | ["context.customizer": "pending"]
    }

    void "the lookup of a persisted document that a request waits for when it times out is cancelled in the context of the request"() {
        given:
        start(["graphql.execution.timeout": "300ms", "graphql.persisted-documents.enabled": true, "context.store": true])

        when:
        def response = connect().withCloseable { it.send("/graphql?n=1", new Body("application/json", '{"documentId":"pending"}')) }

        then:
        response.errors[0].extensions.classification == "TIMEOUT"
        CANCELLED.get(10, TimeUnit.SECONDS) == "/graphql?n=1"
    }

    void "a document is checked in the context of its request before it is registered, when another thread gives the result"() {
        given:
        start(["graphql.persisted-documents.enabled": true, "context.interceptor": "result"])
        String document = "{ checked(value: 1) }"
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(document.getBytes(StandardCharsets.UTF_8)))
        String extensions = '"extensions":{"persistedQuery":{"version":1,"sha256Hash":"' + hash + '"}}'

        when:
        def responses = connect().withCloseable {
            [it.send("/graphql?n=1", new Body("application/json", '{"query":"' + document + '",' + extensions + '}')),
             it.send("/graphql?n=1", new Body("application/json", '{' + extensions + '}'))]
        }

        then: "the second request finds the document that the first registered"
        responses == [[data: [checked: "checked"]]] * 2
        CHECKED as Set == ["/graphql?n=1"] as Set
    }

    void "an observer is told that a request ended with #outcome in the context of the request"() {
        given:
        start(["context.observer": true] + properties)

        when:
        connect().withCloseable {
            left ? it.leave("/graphql?n=1", json(document)) : it.send("/graphql?n=1", json(document))
        }

        then:
        server.applicationContext.getBean(RecordingObserver).ended.get(10, TimeUnit.SECONDS) == [outcome, "/graphql?n=1"]

        where:
        outcome                         | document      | left  | properties
        GraphQLRequestOutcome.SUCCESS   | "{ fetched }" | false | ["context.interceptor": "result"]
        GraphQLRequestOutcome.TIMEOUT   | "{ pending }" | false | ["graphql.execution.timeout": "300ms"]
        GraphQLRequestOutcome.CANCELLED | "{ pending }" | true  | [:]
    }

    void "the roles of a user are found in the context of the request for a field of a value that another thread gives"() {
        given:
        start()

        when:
        def response = connect().withCloseable { it.send("/graphql?n=1", json("{ account { owner } }")) }

        then:
        response == [data: [account: [owner: "owner"]]]
    }

    void "the roles of a user are found in the context of the request for each event that another thread gives"() {
        given:
        start()

        when:
        String events = eventStream("subscription { guarded }", "text/event-stream")

        then:
        events.count('data: {"data":{"guarded":"event"}}') == 2
    }

    void "#description is written in the context of the request when another thread gives it, for a client that accepts #accept"() {
        given:
        start(["context.serializer": true] + properties)

        when:
        String response = eventStream(document, accept)

        then:
        response.contains(expected)
        server.applicationContext.getBean(RecordingSerializer).seen as Set == ["/graphql?n=1"] as Set

        where:
        [[description, document, expected, properties], accept] << [[
                ["the result of a query", "{ fetched }", '{"data":{"fetched":"/graphql?n=1"}}', ["context.interceptor": "result"]],
                ["an event", "subscription { ticks }", '{"data":{"ticks":{"at":"/graphql?n=1"}}}', [:]],
                ["the error of a source that fails", "subscription { broken }", '"message":"/graphql?n=1"', [:]]
        ], ["text/event-stream", "application/json, text/event-stream"]].combinations()
    }

    void "the source of an event stream runs in the context of the request, for a client that accepts #accept"() {
        given:
        start()

        expect: "the request that it is subscribed to in, and the one that it gives each event in"
        eventStream("subscription { pulled }", accept).count('data: {"data":{"pulled":"/graphql?n=1 /graphql?n=1"}}') == 2

        where:
        accept << ["text/event-stream", "application/json, text/event-stream"]
    }

    void "the source of an event stream is cancelled in the context of the request when the client leaves"() {
        given:
        start()

        when:
        connect().withCloseable { it.leave("/graphql?n=1", json("subscription { open }"), "text/event-stream") }

        then:
        CANCELLED.get(10, TimeUnit.SECONDS) == "/graphql?n=1"
    }

    void "an operation of a graphql-ws connection runs in the context of the request that opened the connection"() {
        given:
        startWithoutReactorHooks()
        String request = "/graphql-ws"

        expect:
        webSocket(request) { it.execute("{ fetched resolved inline intercepted }") }*.payload ==
                [[data: [fetched: request, resolved: request, inline: request, intercepted: request]]]
    }

    void "the source of a graphql-ws subscription runs in the context of the request that opened the connection, with #properties"() {
        given:
        startWithoutReactorHooks(properties)

        when:
        def messages = webSocket("/graphql-ws") { it.execute("subscription { pulled }") }

        then:
        messages*.payload == [[data: [pulled: "/graphql-ws /graphql-ws"]]] * 2

        where:
        properties << [[:], ["context.interceptor": "result"]]
    }

    void "the source of a graphql-ws subscription is cancelled in the context of the request that opened the connection when the client #action"() {
        given:
        startWithoutReactorHooks()

        when:
        webSocket("/graphql-ws") { it.start("subscription { open }", completed) }

        then:
        CANCELLED.get(10, TimeUnit.SECONDS) == "/graphql-ws"

        where:
        action                  | completed
        "completes it"          | true
        "closes the connection" | false
    }

    void "#description of a graphql-ws operation is written in the context of the request that opened the connection"() {
        given:
        startWithoutReactorHooks(properties)

        when:
        def messages = webSocket("/graphql-ws") { it.execute(document) }

        then:
        messages*.payload == [[data: data]] * count

        where:
        description             | document                 | properties                        | count | data
        "the result of a query" | "{ written }"            | ["context.interceptor": "result"] | 1     | [written: [at: "/graphql-ws"]]
        "an event"              | "subscription { ticks }" | [:]                               | 2     | [ticks: [at: "/graphql-ws"]]
    }

    void "a deferred fragment is fetched, mapped and written in the context of the request, for a client that accepts #accept, with #properties"() {
        given:
        startWithoutReactorHooks(INCREMENTAL + ["context.serializer": true] + properties)

        when:
        String response = eventStream(DEFERRED, accept)

        then:
        response.contains('"deferred":"/graphql?n=1"')
        response.contains('"writtenLater":{"at":"/graphql?n=1"}')
        response.contains('"message":"/graphql?n=1"')
        server.applicationContext.getBean(RecordingSerializer).seen as Set == ["/graphql?n=1"] as Set

        where:
        [accept, properties] << [INCREMENTAL_ACCEPT, [
                [:], ["graphql.execution.timeout": "30s"], ["context.interceptor": "result"]
        ]].combinations()
    }

    void "a deferred fragment of a graphql-ws operation is fetched, mapped and written in the context of the request that opened the connection, with #properties"() {
        given:
        startWithoutReactorHooks(INCREMENTAL + properties)

        when:
        def payloads = webSocket("/graphql-ws") { it.execute(DEFERRED) }*.payload

        then:
        payloads*.data == [[fetched: "/graphql-ws"], null]
        payloads[1].incremental*.data == [[deferred: "/graphql-ws", failing: null, writtenLater: [at: "/graphql-ws"]]]
        payloads[1].incremental*.errors*.message == [["/graphql-ws"]]

        where:
        properties << [[:], ["graphql.execution.timeout": "30s"], ["context.interceptor": "result"]]
    }

    void "the pending value of a deferred fragment is cancelled in the context of the request at the deadline, for a client that accepts #accept"() {
        given:
        startWithoutReactorHooks(INCREMENTAL + ["graphql.execution.timeout": "300ms"])

        when:
        String response = eventStream(DEFERRED_PENDING, accept)

        then:
        response.contains("The operation did not complete within")
        CANCELLED.get(10, TimeUnit.SECONDS) == "/graphql?n=1"

        where:
        accept << INCREMENTAL_ACCEPT
    }

    void "the pending value of a deferred fragment is cancelled in the context of the request when the client leaves, which accepts #accept"() {
        given:
        startWithoutReactorHooks(INCREMENTAL)

        when:
        connect().withCloseable { it.leave("/graphql?n=1", json(DEFERRED_PENDING), accept) }

        then:
        CANCELLED.get(10, TimeUnit.SECONDS) == "/graphql?n=1"

        where:
        accept << INCREMENTAL_ACCEPT
    }

    void "the pending value of an operation that defers fragments is cancelled in the context of its request when #description"() {
        given:
        startWithoutReactorHooks(INCREMENTAL + properties)
        def executor = server.applicationContext.getBean(GraphQLExecutor) as DefaultGraphQLExecutor
        GraphQLRequest request = GraphQLRequest.builder("{ pending ... @defer { fetched } }").incrementalDelivery(true).build()

        when:
        CompletableFuture<ExecutionResult> result = ServerRequestContext.with(HttpRequest.GET("/graphql?n=1"), {
            executor.execute(request).toCompletableFuture()
        } as Supplier<CompletableFuture<ExecutionResult>>)
        PENDING.get(10, TimeUnit.SECONDS)
        Thread.start { end.call(executor, result) }

        then:
        CANCELLED.get(10, TimeUnit.SECONDS) == "/graphql?n=1"

        where:
        description              | properties                           | end
        "the caller cancels it"  | [:]                                    | { closing, waiting -> waiting.cancel(false) }
        "the deadline passes"    | ["graphql.execution.timeout": "300ms"] | { closing, waiting -> }
        "the executor is closed" | ["graphql.execution.timeout": "30s"]   | { closing, waiting -> closing.close() }
    }

    void "an observer is told in the context of the request that the payloads of an operation ended with #outcome"() {
        given:
        startWithoutReactorHooks(INCREMENTAL + ["context.observer": true] + properties)

        when:
        if (left) {
            connect().withCloseable { it.leave("/graphql?n=1", json(document), "multipart/mixed") }
        } else {
            eventStream(document, "multipart/mixed")
        }

        then:
        server.applicationContext.getBean(RecordingObserver).ended.get(10, TimeUnit.SECONDS) == [outcome, "/graphql?n=1"]

        where:
        outcome                         | document                            | left  | properties
        GraphQLRequestOutcome.SUCCESS   | "{ fetched ... @defer { later } }"  | false | [:]
        GraphQLRequestOutcome.TIMEOUT   | DEFERRED_PENDING                    | false | ["graphql.execution.timeout": "300ms"]
        GraphQLRequestOutcome.CANCELLED | DEFERRED_PENDING                    | true  | [:]
    }

    void "a graphql-ws connection interceptor runs in the context of the request that opened the connection after one that waits for another thread"() {
        given:
        startWithoutReactorHooks(["context.connection": true])

        expect:
        webSocket("/graphql-ws") { it.acknowledged }.payload == [called: "/graphql-ws", subscribed: "/graphql-ws"]
    }

    private void start(Map<String, Object> properties = [:]) {
        server = ApplicationContext.run(EmbeddedServer, [
                "spec.name"                      : SPEC,
                "graphql.http.batching.enabled"  : true,
                "graphql.http.multipart.enabled" : true,
                "graphql.http.sse.enabled"       : true,
                "graphql.graphql-ws.enabled"     : true
        ] + properties)
    }

    /**
     * Starts the server as in an application without Micronaut Reactor, whose hooks restore the
     * context of a stream.
     */
    private void startWithoutReactorHooks(Map<String, Object> properties = [:]) {
        start([
                "reactor.enable-automatic-context-propagation"    : false,
                "reactor.enable-schedule-hook-context-propagation": false
        ] + properties)
        // those that the application of another spec enabled
        Hooks.disableAutomaticContextPropagation()
    }

    private String eventStream(String document, String accept) {
        return server.applicationContext.createBean(HttpClient, server.URL).withCloseable {
            it.toBlocking().retrieve(HttpRequest.POST("/graphql?n=1", [query: document]).accept(accept.split(", ")), String)
        }
    }

    private <T> T webSocket(String uri, Closure<T> actions) {
        return server.applicationContext.createBean(WebSocketClient, server.URI).withCloseable { client ->
            Flux.from(client.connect(GraphQLWsClient, uri)).blockFirst(Duration.ofSeconds(10)).withCloseable {
                actions.call(new WebSocketConnection(it))
            }
        }
    }

    private Connection connect() {
        return new Connection(server.port, server.applicationContext.getBean(JsonMapper))
    }

    private static Map<String, Object> seenBy(String request) {
        return [fetched: request, resolved: request, inline: request, reactive: request, published: request, intercepted: request]
    }

    private static Body json(String document) {
        return new Body("application/json", '{"query":"' + document + '"}')
    }

    private static Body multipart(String document) {
        return new Body("multipart/form-data; boundary=X", [
                "--X", 'Content-Disposition: form-data; name="operations"', "", '{"query":"' + document + '"}',
                "--X", 'Content-Disposition: form-data; name="map"', "", "{}",
                "--X--", ""].join("\r\n"))
    }

    static String currentRequest() {
        return ServerRequestContext.currentRequest().map { it.uri.toString() }.orElse("none")
    }

    static Mono<String> currentRequestLater() {
        return Mono.fromSupplier { currentRequest() }.subscribeOn(Schedulers.boundedElastic())
    }

    static <T> CompletableFuture<T> onAnotherThread(Supplier<T> value) {
        CompletableFuture<T> future = new CompletableFuture<>()
        Thread caller = Thread.currentThread()
        Thread.start {
            // once the calling thread has left the operation, which then continues on this thread
            for (int i = 0; i < 1000 && caller.stackTrace.any { it.className.startsWith("io.micronaut.graphql.") }; i++) {
                Thread.sleep(5)
            }
            try {
                future.complete(value.get())
            } catch (Throwable e) {
                future.completeExceptionally(e)
            }
        }
        return future
    }

    static <T> CompletableFuture<T> pendingUntilCancelled() {
        CompletableFuture<T> pending = new CompletableFuture<>()
        pending.whenComplete { value, error -> CANCELLED.complete(currentRequest()) }
        PENDING.complete(true)
        return pending
    }

    static void emit(int count, FluxSink<Object> sink, Supplier<Object> event) {
        onAnotherThread {
            try {
                count.times { sink.next(event.get()) }
                sink.complete()
            } catch (Throwable e) {
                sink.error(e)
            }
        }
    }

    static record Body(String contentType, String content) {
    }

    /**
     * A value that tells the request in whose context it is written.
     */
    static class Written extends AbstractMap<String, Object> {
        @Override
        Set<Map.Entry<String, Object>> entrySet() {
            // qualified, as a property of a map is one of its entries
            return Map.<String, Object> of("at", GraphQLRequestContextSpec.currentRequest()).entrySet()
        }
    }

    /**
     * A graphql-ws connection that is acknowledged.
     */
    static class WebSocketConnection {

        final def acknowledged
        private final GraphQLWsClient client

        WebSocketConnection(GraphQLWsClient client) {
            this.client = client
            client.send(new ConnectionInitMessage())
            this.acknowledged = client.nextResponse()
        }

        /**
         * Starts an operation, and completes it, or leaves it running, after its first result.
         */
        void start(String document, boolean completed) {
            client.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload(document)))
            assert client.nextResponse() != null
            if (completed) {
                client.send(new CompleteMessage("1"))
                CANCELLED.get(10, TimeUnit.SECONDS)
            }
        }

        /**
         * @return the results of an operation
         */
        List<Object> execute(String document) {
            client.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload(document)))
            List<Object> results = []
            def message
            while ((message = client.nextResponse()).messageType != "complete") {
                results << message
            }
            return results
        }
    }

    /**
     * A connection that sends requests one after another.
     */
    static class Connection implements Closeable {

        private static final long BODY_DELAY_MILLIS = 200

        private final JsonMapper jsonMapper
        private final Socket socket

        Connection(int port, JsonMapper jsonMapper) {
            this.jsonMapper = jsonMapper
            this.socket = new Socket("localhost", port)
            socket.tcpNoDelay = true
            socket.soTimeout = 30_000
        }

        /**
         * Sends a request at once.
         */
        Object send(String uri, Body body) {
            write(headers(uri, body) + body.content())
            return readResponse()
        }

        /**
         * Sends a request, and leaves when the server handles it.
         */
        void leave(String uri, Body body, String accept = "*/*") {
            write(headers(uri, body, accept) + body.content())
            Thread.sleep(BODY_DELAY_MILLIS)
            socket.close()
        }

        /**
         * Sends the body of a request some time after its headers, when the server already handles
         * the request.
         */
        Object sendInParts(String uri, Body body) {
            write(headers(uri, body))
            Thread.sleep(BODY_DELAY_MILLIS)
            write(body.content())
            return readResponse()
        }

        private void write(String text) {
            socket.outputStream.write(text.getBytes(StandardCharsets.UTF_8))
        }

        private static String headers(String uri, Body body, String accept = "*/*") {
            return ["POST " + uri + " HTTP/1.1", "Host: localhost", "Accept: " + accept, "Content-Type: " + body.contentType(),
                    "GraphQL-Require-Preflight: true", "Content-Length: " + body.content().getBytes(StandardCharsets.UTF_8).length, "", ""].join("\r\n")
        }

        private Object readResponse() {
            String status = readLine()
            int length = -1
            String line
            while (!(line = readLine()).empty) {
                if (line.toLowerCase(Locale.ROOT).startsWith("content-length:")) {
                    length = line.substring(line.indexOf(":") + 1).trim() as int
                }
            }
            assert status.startsWith("HTTP/1.1 ") && length >= 0
            return jsonMapper.readValue(socket.inputStream.readNBytes(length), Argument.OBJECT_ARGUMENT)
        }

        private String readLine() {
            StringBuilder line = new StringBuilder()
            int b
            while ((b = socket.inputStream.read()) != 10) {
                assert b >= 0
                line.append((char) b)
            }
            return line.toString().trim()
        }

        @Override
        void close() {
            socket.close()
        }
    }

    static record Added(String value) implements PropagatedContextElement {
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Schema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                scalar Any
                type Query {
                    fetched: String
                    resolved: String
                    inline: String
                    reactive: String
                    published: String
                    intercepted: String
                    loaded: String
                    added: String
                    later: String
                    failing: String
                    pending: String
                    parent: Parent
                    account: Account
                    checked(value: Any): String
                    written: Any
                    writtenLater: Any
                }
                type Parent { loaded: String }
                type Account { owner: String }
                type Subscription { events: Event guarded: String ticks: Any broken: String pulled: String open: String }
                type Event { failing: String }
            """))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    static class Api {

        @Query
        String resolved() {
            return currentRequest()
        }

        @Query
        @NonBlocking
        String inline() {
            return currentRequest()
        }

        @Query
        Mono<String> reactive() {
            return currentRequestLater()
        }

        @Field
        @RolesAllowed("USER")
        String owner(@Source Account account) {
            return "owner"
        }

        @Subscription
        Publisher<String> pulled() {
            return Flux.<String> defer {
                String subscribed = currentRequest()
                Flux.range(1, 2).map { subscribed + " " + currentRequest() }
            }
        }

        @Subscription
        Publisher<String> open() {
            return Flux.<String> never().startWith("open").doOnCancel { CANCELLED.complete(currentRequest()) }
        }

        @Subscription
        @RolesAllowed("USER")
        Publisher<String> guarded() {
            return Flux.<String> create { emit(2, it) { "event" } }
        }
    }

    @Introspected
    static class Account {
    }

    /**
     * Gives the user of the current request a role.
     */
    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class CurrentRequestRolesResolver implements GraphQLRolesResolver {
        @Override
        Collection<String> roles(GraphQLRequest request, GraphQLContext context) {
            return currentRequest() == "none" ? null : ["USER"]
        }
    }

    /**
     * Records the request in whose context each literal is parsed, to execute or to validate a document.
     */
    static class AnyCoercing implements Coercing<Object, Object> {
        @Override
        Object serialize(Object value, GraphQLContext context, Locale locale) {
            return value
        }

        @Override
        Object parseLiteral(Value<?> value, CoercedVariables variables, GraphQLContext context, Locale locale) {
            CHECKED << currentRequest()
            return "literal"
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class DataFetchers implements RuntimeWiringConfigurer {
        @Override
        void configure(RuntimeWiring.Builder builder) {
            builder.scalar(GraphQLScalarType.newScalar().name("Any").coercing(new AnyCoercing()).build())
            builder.type(TypeRuntimeWiring.newTypeWiring("Query")
                    .dataFetcher("fetched", { env -> currentRequest() } as DataFetcher)
                    .dataFetcher("published", { env -> currentRequestLater() } as DataFetcher)
                    .dataFetcher("intercepted", { DataFetchingEnvironment env -> env.graphQlContext.get("intercepted") } as DataFetcher)
                    .dataFetcher("loaded", { DataFetchingEnvironment env -> env.getDataLoader("request").load("current") } as DataFetcher)
                    .dataFetcher("added", { env -> PropagatedContext.getOrEmpty().find(Added).map { it.value() }.orElse("none") } as DataFetcher)
                    .dataFetcher("later", { env -> onAnotherThread { "later" } } as DataFetcher)
                    .dataFetcher("failing", { env -> onAnotherThread { throw new IllegalStateException("failed") } } as DataFetcher)
                    .dataFetcher("pending", { env -> pendingUntilCancelled() } as DataFetcher)
                    .dataFetcher("account", { env -> onAnotherThread { new Account() } } as DataFetcher)
                    .dataFetcher("checked", { env -> "checked" } as DataFetcher)
                    .dataFetcher("written", { env -> new Written() } as DataFetcher)
                    .dataFetcher("writtenLater", { env -> onAnotherThread { new Written() } } as DataFetcher)
                    .dataFetcher("parent", { env -> onAnotherThread { [:] } } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Parent")
                            .dataFetcher("loaded", { DataFetchingEnvironment env -> env.getDataLoader("request").load("loaded") } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Subscription")
                            .dataFetcher("events", { env -> Flux.just("event").publishOn(Schedulers.boundedElastic()) } as DataFetcher)
                            .dataFetcher("ticks", { env -> Flux.create { emit(2, it) { new Written() } } } as DataFetcher)
                            .dataFetcher("broken", { env -> Flux.create { emit(1, it) { throw new IllegalStateException("broken") } } } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Event")
                            .dataFetcher("failing", { env -> throw new IllegalStateException("failed") } as DataFetcher))
        }

    }

    @Factory
    @Requires(property = "context.registry")
    static class DataLoaders {

        @RequestScope
        DataLoaderRegistry registry() {
            String request = currentRequest()
            BatchLoader<String, String> loader = { List<String> keys ->
                CompletableFuture.completedFuture(keys.collect { it == "current" ? request : it })
            } as BatchLoader<String, String>
            return new DataLoaderRegistry().register("request", DataLoaderFactory.newDataLoader(loader))
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class RecordingInterceptor implements GraphQLInterceptor {

        @Override
        int getOrder() {
            // after the other interceptors
            return 1
        }

        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            String current = currentRequest()
            request.configureExecutionInput { it.graphQLContext([intercepted: current]) }
            return chain.proceed(request)
        }
    }

    @Singleton
    @Requires(property = "context.interceptor", value = "async")
    static class AsyncInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            return onAnotherThread { request }.thenCompose { chain.proceed(it) }
        }
    }

    @Singleton
    @Requires(property = "context.interceptor", value = "foreign")
    static class ForeignInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            CompletableFuture<ExecutionResult> result = new CompletableFuture<>()
            // e.g. a value that this request waits for, but that another request loads
            Thread.start {
                ServerRequestContext.with(HttpRequest.GET("/other"), {
                    chain.proceed(request).whenComplete { r, e -> e == null ? result.complete(r) : result.completeExceptionally(e) }
                } as Runnable)
            }
            return result
        }
    }

    @Singleton
    @Requires(property = "context.interceptor", value = "adding")
    static class AddingInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            return PropagatedContext.getOrEmpty().plus(new Added("added")).propagate({ chain.proceed(request) } as Supplier)
        }
    }

    @Singleton
    @Requires(property = "context.interceptor", value = "adding-async")
    static class AsyncAddingInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            Supplier<CompletionStage<ExecutionResult>> proceed = PropagatedContext.getOrEmpty().plus(new Added("added"))
                    .wrap({ chain.proceed(request) } as Supplier)
            return onAnotherThread { request }.thenCompose { proceed.get() }
        }
    }

    @Singleton
    @Requires(property = "context.interceptor", value = "replacing")
    static class ReplacingInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            return PropagatedContext.empty().plus(new Added("added")).propagate({ chain.proceed(request) } as Supplier)
        }
    }

    @Singleton
    @Requires(property = "context.interceptor", value = "result")
    static class AsyncResultInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            return chain.proceed(request).thenCompose { result -> onAnotherThread { result } }
        }
    }

    @Singleton
    @Requires(property = "context.interceptor", value = "pending")
    static class PendingInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            return pendingUntilCancelled()
        }
    }

    @Singleton
    @Requires(property = "context.store")
    static class PendingStore implements PersistedDocumentStore {
        @Override
        CompletionStage<String> find(String id) {
            return pendingUntilCancelled()
        }
    }

    @Singleton
    @Requires(property = "context.observer")
    static class RecordingObserver implements GraphQLRequestObserver {

        final CompletableFuture<List<Object>> ended = new CompletableFuture<>()

        @Override
        GraphQLRequestObserver.Observation observe(GraphQLRequest request) {
            return { outcome, result, error -> ended.complete([outcome, currentRequest()]) } as GraphQLRequestObserver.Observation
        }
    }

    @Singleton
    @Requires(property = "context.connection")
    static class WaitingConnectionInterceptor implements GraphQLWsConnectionInterceptor {

        @Override
        int getOrder() {
            return HIGHEST_PRECEDENCE
        }

        @Override
        Publisher<Map<String, Object>> onConnectionInit(Map<String, Object> payload, WebSocketSession session, GraphQLContext context) {
            return Mono.fromFuture(onAnotherThread { [:] })
        }
    }

    @Singleton
    @Requires(property = "context.connection")
    static class RecordingConnectionInterceptor implements GraphQLWsConnectionInterceptor {
        @Override
        Publisher<Map<String, Object>> onConnectionInit(Map<String, Object> payload, WebSocketSession session, GraphQLContext context) {
            String called = currentRequest()
            return Mono.fromSupplier { [called: called, subscribed: currentRequest()] }
        }
    }

    @Singleton
    @Requires(property = "context.customizer", value = "pending")
    static class PendingCustomizer implements GraphQLExecutionInputCustomizer {
        @Override
        Publisher<ExecutionInput> customize(ExecutionInput executionInput, HttpRequest httpRequest,
                                            MutableHttpResponse<String> httpResponse) {
            return Mono.<ExecutionInput> never().doOnCancel { CANCELLED.complete(currentRequest()) }
        }
    }

    /**
     * Records the request in whose context each response is written.
     */
    @Singleton
    @Primary
    @Requires(property = "context.serializer")
    static class RecordingSerializer implements GraphQLJsonSerializer {

        final List<String> seen = new CopyOnWriteArrayList<>()

        private final JsonMapper jsonMapper

        RecordingSerializer(JsonMapper jsonMapper) {
            this.jsonMapper = jsonMapper
        }

        @Override
        String serialize(Object object) {
            seen.add(currentRequest())
            return jsonMapper.writeValueAsString(object)
        }

        @Override
        <T> T deserialize(String json, Class<T> requiredType) {
            return jsonMapper.readValue(json, Argument.of(requiredType))
        }
    }

    @Singleton
    @Requires(property = "context.customizer", value = "async")
    static class AsyncCustomizer implements GraphQLExecutionInputCustomizer {
        @Override
        Publisher<ExecutionInput> customize(ExecutionInput executionInput, HttpRequest httpRequest,
                                            MutableHttpResponse<String> httpResponse) {
            return Mono.fromFuture(onAnotherThread { executionInput })
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class ExceptionResolver implements GraphQLExceptionResolver {
        @Override
        GraphQLError resolve(Throwable exception, GraphQLError error) {
            return GraphQLError.newError().message(currentRequest()).errorType(ErrorType.DataFetchingException).build()
        }
    }
}
