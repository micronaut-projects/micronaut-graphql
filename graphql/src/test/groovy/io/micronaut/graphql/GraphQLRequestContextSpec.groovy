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
import graphql.GraphQLError
import graphql.schema.DataFetcher
import graphql.schema.DataFetchingEnvironment
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Primary
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.NonBlocking
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.core.propagation.PropagatedContextElement
import io.micronaut.core.type.Argument
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.binding.RuntimeWiringConfigurer
import io.micronaut.graphql.binding.TypeDefinitionRegistryConfigurer
import io.micronaut.http.HttpRequest
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.context.ServerRequestContext
import io.micronaut.json.JsonMapper
import io.micronaut.runtime.http.scope.RequestScope
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import org.dataloader.BatchLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderRegistry
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import reactor.core.scheduler.Schedulers
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.nio.charset.StandardCharsets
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
    static volatile CompletableFuture<String> CANCELLED = new CompletableFuture<>()

    @AutoCleanup
    EmbeddedServer server

    def setup() {
        CANCELLED = new CompletableFuture<>()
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

    private void start(Map<String, Object> properties = [:]) {
        server = ApplicationContext.run(EmbeddedServer, [
                "spec.name"                      : SPEC,
                "graphql.http.batching.enabled"  : true,
                "graphql.http.multipart.enabled" : true
        ] + properties)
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
        return pending
    }

    static record Body(String contentType, String content) {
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

        private static String headers(String uri, Body body) {
            return ["POST " + uri + " HTTP/1.1", "Host: localhost", "Content-Type: " + body.contentType(),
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
                }
                type Parent { loaded: String }
                type Subscription { events: Event }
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
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class DataFetchers implements RuntimeWiringConfigurer {
        @Override
        void configure(RuntimeWiring.Builder builder) {
            builder.type(TypeRuntimeWiring.newTypeWiring("Query")
                    .dataFetcher("fetched", { env -> currentRequest() } as DataFetcher)
                    .dataFetcher("published", { env -> currentRequestLater() } as DataFetcher)
                    .dataFetcher("intercepted", { DataFetchingEnvironment env -> env.graphQlContext.get("intercepted") } as DataFetcher)
                    .dataFetcher("loaded", { DataFetchingEnvironment env -> env.getDataLoader("request").load("current") } as DataFetcher)
                    .dataFetcher("added", { env -> PropagatedContext.getOrEmpty().find(Added).map { it.value() }.orElse("none") } as DataFetcher)
                    .dataFetcher("later", { env -> onAnotherThread { "later" } } as DataFetcher)
                    .dataFetcher("failing", { env -> onAnotherThread { throw new IllegalStateException("failed") } } as DataFetcher)
                    .dataFetcher("pending", { env -> pendingUntilCancelled() } as DataFetcher)
                    .dataFetcher("parent", { env -> onAnotherThread { [:] } } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Parent")
                            .dataFetcher("loaded", { DataFetchingEnvironment env -> env.getDataLoader("request").load("loaded") } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Subscription")
                            .dataFetcher("events", { env -> Flux.just("event").publishOn(Schedulers.boundedElastic()) } as DataFetcher))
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
