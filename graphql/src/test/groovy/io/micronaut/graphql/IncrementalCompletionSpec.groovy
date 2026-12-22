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
import graphql.GraphQLError
import graphql.incremental.DelayedIncrementalPartialResult
import graphql.incremental.IncrementalExecutionResult
import graphql.schema.Coercing
import graphql.schema.DataFetcher
import graphql.schema.GraphQLScalarType
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.graphql.ws.CompleteMessage
import io.micronaut.graphql.ws.ConnectionAckMessage
import io.micronaut.graphql.ws.ConnectionInitMessage
import io.micronaut.graphql.ws.ErrorMessage
import io.micronaut.graphql.ws.GraphQLWsClient
import io.micronaut.graphql.ws.NextMessage
import io.micronaut.graphql.ws.SubscribeMessage
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.client.HttpClient
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.websocket.WebSocketClient
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * An operation that defers fragments, and the events of a subscription, end whatever the
 * application throws meanwhile: an {@link Error} too, and one that Reactor takes for fatal, such
 * as a {@link LinkageError}, which it throws rather than signals.
 */
class IncrementalCompletionSpec extends Specification {

    // the name that the WebSocket client of the tests of graphql-ws needs
    static final String SPEC = "GraphQLWsIncrementalCompletionSpec"
    static final List<Error> ERRORS = [new AssertionError("unexpected"), new NoClassDefFoundError("example/Missing")]
    static final List<Throwable> FAILURES = [new IllegalStateException("cannot be cancelled"), new NoClassDefFoundError("example/Missing")]
    static final Executor LATER = CompletableFuture.delayedExecutor(20, TimeUnit.MILLISECONDS)

    /**
     * What throws as GraphQL Java executes a deferred fragment, and the selection that has it.
     */
    static final List<List<String>> EXECUTED = [
            ["data fetcher", "... @defer { throwing }"],
            ["data fetcher, later,", "... @defer { throwingLater }"],
            ["scalar", "... @defer { unserializable }"],
            ["scalar, later,", "... @defer { unserializableLater }"],
            ["scalar of a property", "holder { ... @defer { property } }"],
            ["scalar of a fragment in another", "... @defer { holder { __typename ... @defer { property } } }"],
    ]

    /**
     * What throws as the payload of a deferred fragment is mapped or written.
     */
    static final List<List<String>> WRITTEN = [
            ["value", "... @defer { unwritable }"],
            ["exception handler", "... @defer { failing }"],
    ]

    /**
     * The media types of an incremental response, and what ends its body.
     */
    static final List<List<String>> STREAMS = [
            ["multipart/mixed;deferSpec=20220824, application/json", "\r\n-----\r\n"],
            ["text/event-stream", "event: complete\ndata:\n\n"],
    ]

    /**
     * What an operation cannot cancel, the type of the operation, and its selection.
     */
    static final List<List<String>> UNCANCELLABLE = [
            ["events", "subscription", "{ uncancellable }"],
            ["pending fetch", "query", "{ hello ... @defer { uncancellable } }"],
    ]

    static volatile Throwable failure

    @Shared
    @AutoCleanup
    EmbeddedServer embeddedServer = ApplicationContext.run(EmbeddedServer, [
            "spec.name"                            : SPEC,
            "spec.incremental-failing"             : true,
            "graphql.http.sse.enabled"             : true,
            "graphql.graphql-ws.enabled"           : true,
            "graphql.execution.incremental.enabled": true,
    ])

    @Shared
    @AutoCleanup
    HttpClient httpClient = embeddedServer.applicationContext.createBean(HttpClient, embeddedServer.URL)

    void "a #accept response ends though a deferred #what throws a #error.class.simpleName"() {
        given:
        failure = error

        when:
        String body = post([query: "{ hello $selection }".toString()], accept).body()

        then:
        body.contains('"hello":"world"')
        body.contains("Internal server error")
        body.endsWith(end)

        where:
        [[what, selection], [accept, end], error] << [EXECUTED, STREAMS, ERRORS].combinations() + [WRITTEN, STREAMS, ERRORS.take(1)].combinations()
    }

    void "an operation of a graphql-ws connection ends though a deferred #what throws a #error.class.simpleName"() {
        given:
        failure = error
        WebSocketClient wsClient = embeddedServer.applicationContext.createBean(WebSocketClient, embeddedServer.URI)
        GraphQLWsClient client = Flux.from(wsClient.connect(GraphQLWsClient, "/graphql-ws")).blockFirst()
        client.send(new ConnectionInitMessage())
        assert client.nextResponse() instanceof ConnectionAckMessage

        when:
        client.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload("{ hello $selection }".toString())))
        List<String> messages = []
        while (messages.empty || messages.last() == "NextMessage") {
            messages << client.nextResponse().getClass().simpleName
        }

        then: "the initial result and the payloads of the fragments, then what ends the operation"
        messages.first() == "NextMessage"
        messages.last() in ["ErrorMessage", "CompleteMessage"]

        cleanup:
        client?.close()
        wsClient?.close()

        where:
        [[what, selection], error] << [EXECUTED, ERRORS].combinations() + [WRITTEN, ERRORS.take(1)].combinations()
    }

    void "a subscription over #transport ends though its source throws a #error.class.simpleName"() {
        given:
        failure = error

        expect:
        "$events"("subscription { failing }").contains("Internal server error")

        where:
        [[transport, events], error] << [[["server-sent events", "serverSentEvents"], ["graphql-ws", "webSocketMessage"]], ERRORS].combinations()
    }

    void "a request whose observer throws a #error.class.simpleName once it completes ends: #document"() {
        given:
        failure = error

        when:
        ExecutionResult result = execute(embeddedServer, document)

        then:
        result.data == [hello: "world"]

        when:
        List<DelayedIncrementalPartialResult> payloads = result instanceof IncrementalExecutionResult
                ? collect(result.incrementalItemPublisher) : []

        then:
        payloads*.incremental*.data.flatten() == deferred

        where:
        [[document, deferred], error] << [
                [["query Observed { hello }", []], ["query Observed { hello ... @defer { later } }", [[later: "later"]]]],
                ERRORS
        ].combinations()
    }

    void "a request whose interceptor drops the result is answered, though cancelling the #source throws a #cancelFailure.class.simpleName"() {
        given:
        failure = cancelFailure

        when:
        def result = execute(embeddedServer, "$operation Dropped $selection".toString()).data

        then:
        result == [replaced: true]

        where:
        [[source, operation, selection], cancelFailure] << [UNCANCELLABLE, FAILURES].combinations()
    }

    void "a request whose interceptor fails after its execution ends, though cancelling the #source throws a #cancelFailure.class.simpleName"() {
        given:
        failure = cancelFailure

        when:
        execute(embeddedServer, "$operation Refused $selection".toString())

        then:
        ExecutionException e = thrown()
        e.cause.message == "refused"

        where:
        [[source, operation, selection], cancelFailure] << [UNCANCELLABLE, FAILURES].combinations()
    }

    void "closing the executor ends events and payloads, though cancelling the #source throws a #cancelFailure.class.simpleName"() {
        given:
        failure = cancelFailure
        EmbeddedServer closing = ApplicationContext.run(EmbeddedServer, [
                "spec.incremental-failing"             : true,
                "graphql.execution.incremental.enabled": true,
        ])
        ExecutionResult result = execute(closing, "$operation $selection".toString())
        Publisher<?> publisher = result instanceof IncrementalExecutionResult ? result.incrementalItemPublisher : result.data as Publisher<?>
        CompletableFuture<List<?>> received = Flux.from(publisher).collectList().toFuture()

        when:
        (closing.applicationContext.getBean(GraphQLExecutor) as DefaultGraphQLExecutor).close()
        def last = received.get(3, TimeUnit.SECONDS).last()

        then:
        (last instanceof DelayedIncrementalPartialResult ? last.incremental[0].errors : last.errors)*.errorType == [GraphQLErrorType.UNAVAILABLE]

        cleanup:
        closing?.close()

        where:
        [[source, operation, selection], cancelFailure] << [UNCANCELLABLE, FAILURES].combinations()
    }

    void "the deadline ends an operation, though cancelling a pending fetch throws a #cancelFailure.class.simpleName: #document"() {
        given:
        failure = cancelFailure
        EmbeddedServer limited = ApplicationContext.run(EmbeddedServer, [
                "spec.incremental-failing"             : true,
                "graphql.execution.incremental.enabled": true,
                "graphql.execution.timeout"            : "300ms",
        ])

        when:
        ExecutionResult result = execute(limited, document)
        List<GraphQLError> errors = result instanceof IncrementalExecutionResult
                ? collect(result.incrementalItemPublisher)*.incremental.flatten()*.errors.flatten()
                : result.errors

        then:
        errors*.errorType == [GraphQLErrorType.TIMEOUT]

        cleanup:
        limited?.close()

        where:
        [document, cancelFailure] << [["{ hello uncancellable }", "{ hello ... @defer { uncancellable } }"], FAILURES].combinations()
    }

    private String serverSentEvents(String document) {
        post([query: document], "text/event-stream").body()
    }

    private String webSocketMessage(String document) {
        WebSocketClient wsClient = embeddedServer.applicationContext.createBean(WebSocketClient, embeddedServer.URI)
        GraphQLWsClient client = Flux.from(wsClient.connect(GraphQLWsClient, "/graphql-ws")).blockFirst()
        try {
            client.send(new ConnectionInitMessage())
            assert client.nextResponse() instanceof ConnectionAckMessage
            client.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload(document)))
            return String.valueOf(client.nextResponse()?.payload)
        } finally {
            client.close()
            wsClient.close()
        }
    }

    private static ExecutionResult execute(EmbeddedServer server, String document) {
        server.applicationContext.getBean(GraphQLExecutor)
                .execute(GraphQLRequest.builder(document).incrementalDelivery(true).build())
                .toCompletableFuture().get(3, TimeUnit.SECONDS)
    }

    private static <T> List<T> collect(Publisher<T> publisher) {
        Flux.from(publisher).collectList().toFuture().get(3, TimeUnit.SECONDS)
    }

    private HttpResponse<String> post(Map<String, Object> body, String accept) {
        Flux.from(httpClient.exchange(HttpRequest.POST("/graphql", body).header("Accept", accept), String))
                .next().toFuture().get(3, TimeUnit.SECONDS)
    }

    /**
     * Drops the result of an execution, for one of its own or for an error.
     */
    @Singleton
    @Requires(property = "spec.incremental-failing")
    static class DroppingInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            CompletionStage<ExecutionResult> stage = chain.proceed(request)
            if (request.document.contains("Dropped")) {
                return stage.thenApply { result -> ExecutionResult.newExecutionResult().data([replaced: true]).build() }
            }
            if (request.document.contains("Refused")) {
                return stage.thenApply { result -> throw new IllegalStateException("refused") }
            }
            return stage
        }
    }

    @Singleton
    @Requires(property = "spec.incremental-failing")
    static class FailingObserver implements GraphQLRequestObserver {
        @Override
        GraphQLRequestObserver.Observation observe(GraphQLRequest request) {
            boolean failing = request.document.contains("Observed")
            return { outcome, result, error ->
                if (failing) {
                    throw failure
                }
            } as GraphQLRequestObserver.Observation
        }
    }

    @Singleton
    @Requires(property = "spec.incremental-failing")
    static class FailingExceptionHandler implements GraphQLExceptionHandler<IllegalArgumentException> {
        @Override
        GraphQLError handle(IllegalArgumentException exception, GraphQLError error) {
            throw failure
        }
    }

    /**
     * A value that cannot be written to JSON.
     */
    static class Unwritable extends AbstractMap<String, Object> {
        @Override
        Set<Map.Entry<String, Object>> entrySet() {
            // qualified, as a property of a map is one of its entries
            throw IncrementalCompletionSpec.failure
        }

        @Override
        int hashCode() {
            return 1
        }

        @Override
        boolean equals(Object other) {
            return this.is(other)
        }

        @Override
        String toString() {
            return "unwritable"
        }
    }

    /**
     * A pending value that cannot be cancelled.
     */
    static class Uncancellable extends CompletableFuture<String> {
        @Override
        boolean cancel(boolean mayInterruptIfRunning) {
            throw failure
        }
    }

    @Factory
    @Requires(property = "spec.incremental-failing")
    static class SchemaFactory {

        @Bean
        @Singleton
        GraphQL graphQL() {
            def registry = new SchemaParser().parse("""
                scalar Any
                scalar Unserializable
                type Query {
                    hello: String, later: String, unwritable: Any, failing: String, throwing: String, throwingLater: String
                    unserializable: Unserializable, unserializableLater: Unserializable, uncancellable: String
                    holder: Holder
                }
                type Holder { property: Unserializable }
                type Subscription { uncancellable: String, failing: String }
            """)
            def later = { value -> { env -> CompletableFuture.supplyAsync({ value }, LATER) } as DataFetcher }
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .scalar(scalar("Any") { it })
                    .scalar(scalar("Unserializable") { throw failure })
                    .type(TypeRuntimeWiring.newTypeWiring("Query")
                            .dataFetcher("hello", { "world" } as DataFetcher)
                            .dataFetcher("later", later("later"))
                            .dataFetcher("unwritable", later(new Unwritable()))
                            .dataFetcher("failing", { CompletableFuture.supplyAsync({ throw new IllegalArgumentException("failed") }, LATER) } as DataFetcher)
                            .dataFetcher("throwing", { throw failure } as DataFetcher)
                            .dataFetcher("throwingLater", { CompletableFuture.supplyAsync({ throw failure }, LATER) } as DataFetcher)
                            .dataFetcher("unserializable", { "value" } as DataFetcher)
                            .dataFetcher("unserializableLater", later("value"))
                            .dataFetcher("holder", { [property: "value"] } as DataFetcher)
                            .dataFetcher("uncancellable", { new Uncancellable() } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Subscription")
                            // events whose source cannot be cancelled
                            .dataFetcher("uncancellable", { Flux.create { sink -> sink.onDispose { throw failure } } } as DataFetcher)
                            .dataFetcher("failing", { Flux.create { throw failure } } as DataFetcher))
                    .build()
            GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }

        private static GraphQLScalarType scalar(String name, Closure<Object> serializer) {
            GraphQLScalarType.newScalar().name(name).coercing(new Coercing<Object, Object>() {
                @Override
                Object serialize(Object value) {
                    serializer.call(value)
                }
            }).build()
        }
    }
}
