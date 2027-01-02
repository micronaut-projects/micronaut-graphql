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
import graphql.incremental.DelayedIncrementalPartialResult
import graphql.incremental.IncrementalExecutionResult
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.ServerHttpRequest
import io.micronaut.http.body.ByteBody
import io.micronaut.http.body.CloseableAvailableByteBody
import io.micronaut.http.body.CloseableByteBody
import io.micronaut.http.MediaType
import io.micronaut.core.io.buffer.ReadBufferFactory
import io.micronaut.http.multipart.CompletedAttribute
import io.micronaut.http.multipart.CompletedPart
import io.micronaut.http.multipart.FormFieldMetadata
import io.micronaut.http.server.multipart.MultipartBody
import io.micronaut.json.JsonMapper
import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber
import reactor.core.publisher.Flux
import reactor.core.publisher.Sinks
import spock.lang.Specification

import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * Cancelling the response of a POST request cancels the operation it runs, whatever has happened
 * when it is cancelled.
 */
class GraphQLControllerCancellationSpec extends Specification {

    static final String SUBSCRIPTION = '{"query":"subscription { slow }"}'

    List<CompletableFuture<ExecutionResult>> executions = []
    GraphQLExecutor executor = { GraphQLRequest request ->
        def execution = new CompletableFuture<ExecutionResult>()
        executions << execution
        execution
    } as GraphQLExecutor
    QueuedExecutor blocking = new QueuedExecutor()
    GraphQLHttpConfiguration httpConfiguration = new GraphQLHttpConfiguration()
    GraphQLController controller = new GraphQLController(executor, new JacksonGraphQLJsonSerializer(JsonMapper.createDefault()), httpConfiguration,
            new GraphQLExecutionConfiguration(), blocking)
    GraphQLController incrementalController = new GraphQLController(executor, new JacksonGraphQLJsonSerializer(JsonMapper.createDefault()),
            httpConfiguration, new GraphQLExecutionConfiguration().tap { it.incremental.enabled = true }, blocking)

    void "cancelling the response of a JSON request after its body is read cancels the execution"() {
        when:
        CompletionStage<?> response = controller.post(null, null, null, null, json('{"query":"{ slow }"}'))

        then: "the body is read, and the operation is running"
        executions.size() == 1
        !executions[0].done

        when:
        response.toCompletableFuture().cancel(false)

        then:
        executions[0].cancelled
    }

    void "cancelling a batch cancels the running operation and leaves the next one unstarted"() {
        given:
        httpConfiguration.batching.enabled = true

        when:
        CompletionStage<?> response = controller.post(null, null, null, null,
                json('[{"query":"{ first }"},{"query":"{ second }"}]'))

        then:
        executions.size() == 1

        when:
        response.toCompletableFuture().cancel(false)

        then: "the operation itself is cancelled, not only the stage that converts its result"
        executions[0].cancelled
        executions.size() == 1
    }

    void "cancelling a multipart response before the parts are collected never starts the operation"() {
        given:
        def parts = Sinks.many().unicast().<CompletedPart> onBackpressureBuffer()

        when:
        CompletionStage<?> response = controller.postMultipart(multipartBody(parts), multipartRequest())
        response.toCompletableFuture().cancel(false)
        sendParts(parts)
        blocking.runAll()

        then:
        executions.empty
    }

    void "cancelling a multipart response once the parts are collected, before the operation starts, never starts it"() {
        given:
        def parts = Sinks.many().unicast().<CompletedPart> onBackpressureBuffer()

        when: "the parts are collected, and the operation waits for the blocking executor"
        CompletionStage<?> response = controller.postMultipart(multipartBody(parts), multipartRequest())
        sendParts(parts)

        then:
        blocking.tasks.size() == 1
        executions.empty

        when:
        response.toCompletableFuture().cancel(false)
        blocking.runAll()

        then:
        executions.empty
    }

    void "cancelling a multipart response once the operation runs cancels the execution"() {
        given:
        def parts = Sinks.many().unicast().<CompletedPart> onBackpressureBuffer()

        when:
        CompletionStage<?> response = controller.postMultipart(multipartBody(parts), multipartRequest())
        sendParts(parts)
        blocking.runAll()

        then:
        executions.size() == 1
        !executions[0].done

        when:
        response.toCompletableFuture().cancel(false)

        then:
        executions[0].cancelled
    }

    void "a POST body that is buffered after the response is cancelled is released unread"() {
        given:
        CompletableFuture<CloseableAvailableByteBody> buffered = new CompletableFuture<>()
        ByteBody byteBody = Stub(CloseableByteBody) {
            buffer() >> buffered
        }
        CloseableAvailableByteBody body = Mock(CloseableAvailableByteBody)

        when: "the response is cancelled while the body is still being buffered, and the body arrives after"
        CompletionStage<?> response = controller.post(null, null, null, null,
                serverRequest(json('{"query":"{ slow }"}'), byteBody))
        response.toCompletableFuture().cancel(false)
        buffered.complete(body)

        then:
        1 * body.close()
        0 * body.toByteArray()
        executions.empty
    }

    void "cancelling an event stream response while its body is buffered never starts the operation"() {
        given:
        httpConfiguration.sse.enabled = true
        CompletableFuture<CloseableAvailableByteBody> buffered = new CompletableFuture<>()
        ByteBody byteBody = Stub(CloseableByteBody) {
            buffer() >> buffered
        }
        CloseableAvailableByteBody body = Mock(CloseableAvailableByteBody)

        when: "the response is cancelled while the body is still being buffered, and the body arrives after"
        CompletionStage<?> response = controller.post(null, null, null, null,
                serverRequest(eventStream('{"query":"{ slow }"}'), byteBody))
        response.toCompletableFuture().cancel(false)
        buffered.complete(body)

        then:
        1 * body.close()
        0 * body.toByteArray()
        executions.empty
    }

    void "cancelling an event stream response while the operation runs cancels the execution"() {
        given:
        httpConfiguration.sse.enabled = true

        when:
        CompletionStage<?> response = controller.post(null, null, null, null, eventStream('{"query":"{ slow }"}'))

        then: "the body is read, and the operation is running"
        executions.size() == 1
        !executions[0].done

        when:
        response.toCompletableFuture().cancel(false)

        then:
        executions[0].cancelled
    }

    void "the events of a subscription are cancelled when its response is cancelled before the result reaches it"() {
        given:
        boolean cancelled = false
        Flux<ExecutionResult> events = Flux.<ExecutionResult> never().doOnCancel { cancelled = true }
        CompletableFuture<?> response = subscribe(request)

        when: "the response is cancelled once the execution has completed: the last action registered runs first"
        executions[0].whenComplete { result, error -> response.cancel(false) }
        executions[0].complete(ExecutionResult.newExecutionResult().data(events).build())

        then:
        response.cancelled
        cancelled

        where:
        request << [eventStream(SUBSCRIPTION), eventStreamOrJson(SUBSCRIPTION)]
    }

    void "the events of a subscription are cancelled when its response is cancelled as it is made"() {
        given:
        boolean cancelled = false
        Flux<ExecutionResult> events = Flux.<ExecutionResult> never().doOnCancel { cancelled = true }
        CompletableFuture<?> response = subscribe(request)

        when:
        executions[0].complete(resultReadBy(events) { response.cancel(false) })

        then:
        response.cancelled
        cancelled

        where:
        request << [eventStream(SUBSCRIPTION), eventStreamOrJson(SUBSCRIPTION)]
    }

    void "the events of a subscription are cancelled when the client abandons the request as its response is made"() {
        given:
        boolean cancelled = false
        Flux<ExecutionResult> events = Flux.<ExecutionResult> never().doOnCancel { cancelled = true }
        CloseableAvailableByteBody body = Stub(CloseableAvailableByteBody) {
            toByteArray() >> SUBSCRIPTION.getBytes(StandardCharsets.UTF_8)
        }
        ByteBody byteBody = Stub(CloseableByteBody) {
            buffer() >> CompletableFuture.completedFuture(body)
        }
        Runnable abandon = null
        CompletableFuture<?> response = subscribe(serverRequest(eventStream(SUBSCRIPTION), byteBody) { abandon = it })

        when:
        executions[0].complete(resultReadBy(events) { abandon.run() })

        then:
        response.completedExceptionally
        cancelled
    }

    void "the events of a subscription whose response is delivered are left to it"() {
        given:
        boolean cancelled = false
        Flux<ExecutionResult> events = Flux.<ExecutionResult> never().doOnCancel { cancelled = true }
        CompletableFuture<?> response = subscribe(eventStream(SUBSCRIPTION))

        when:
        executions[0].complete(ExecutionResult.newExecutionResult().data(events).build())

        then:
        response.get(5, TimeUnit.SECONDS).status() == HttpStatus.OK

        when: "it is too late to cancel the response"
        response.cancel(false)

        then:
        !cancelled
    }

    void "the payloads of an operation that defers fragments are cancelled when its response is cancelled before the result reaches it: #description"() {
        given:
        boolean cancelled = false
        def payloads = Flux.<DelayedIncrementalPartialResult> never().doOnCancel { cancelled = true }
        CompletableFuture<?> response = respond(this).toCompletableFuture()

        when: "the response is cancelled once the execution has completed: the last action registered runs first"
        executions[0].whenComplete { result, error -> response.cancel(false) }
        executions[0].complete(incremental(payloads) { })

        then:
        response.cancelled
        cancelled

        where:
        [description, respond] << INCREMENTAL_REQUESTS
    }

    void "the payloads of an operation that defers fragments are cancelled when its response is cancelled as it is made: #description"() {
        given:
        boolean cancelled = false
        def payloads = Flux.<DelayedIncrementalPartialResult> never().doOnCancel { cancelled = true }
        CompletableFuture<?> response = respond(this).toCompletableFuture()

        when:
        executions[0].complete(incremental(payloads) { response.cancel(false) })

        then:
        response.cancelled
        cancelled

        where:
        [description, respond] << INCREMENTAL_REQUESTS
    }

    void "the payloads of an operation that defers fragments, whose response is delivered, are left to it: #description"() {
        given:
        boolean cancelled = false
        def payloads = Flux.<DelayedIncrementalPartialResult> never().doOnCancel { cancelled = true }
        CompletableFuture<?> response = respond(this).toCompletableFuture()

        when:
        executions[0].complete(incremental(payloads) { })

        then:
        response.get(5, TimeUnit.SECONDS).status() == HttpStatus.OK

        when: "it is too late to cancel the response"
        response.cancel(false)

        then:
        !cancelled

        where:
        [description, respond] << INCREMENTAL_REQUESTS
    }

    /**
     * The requests of a client that accepts multipart/mixed, each answered by a specification.
     */
    private static final List<List<?>> INCREMENTAL_REQUESTS = [
            ["GET", { GraphQLControllerCancellationSpec spec ->
                spec.incrementalController.get("{ slow }", null, null, null, null, HttpRequest.GET("/graphql").accept("multipart/mixed"))
            }],
            ["POST", { GraphQLControllerCancellationSpec spec ->
                spec.incrementalController.post(null, null, null, null, json('{"query":"{ slow }"}').accept("multipart/mixed"))
            }],
            ["multipart POST", { GraphQLControllerCancellationSpec spec ->
                def parts = Sinks.many().unicast().<CompletedPart> onBackpressureBuffer()
                def response = spec.incrementalController.postMultipart(multipartBody(parts), spec.multipartRequest().accept("multipart/mixed"))
                sendParts(parts)
                spec.blocking.runAll()
                response
            }]
    ]

    /**
     * The result of an operation that defers fragments, which calls an action when the status of its
     * response is found from its errors.
     */
    private IncrementalExecutionResult incremental(Publisher<DelayedIncrementalPartialResult> payloads, Closure<?> action) {
        Stub(IncrementalExecutionResult) {
            isDataPresent() >> true
            getErrors() >> { action(); [] }
            getIncrementalItemPublisher() >> payloads
        }
    }

    private CompletableFuture<?> subscribe(HttpRequest<?> request) {
        httpConfiguration.sse.enabled = true
        httpConfiguration.sse.keepAlive = Duration.ofMinutes(1)
        controller.post(null, null, null, null, request).toCompletableFuture()
    }

    /**
     * The result of a subscription that calls an action when its events are read from it.
     */
    private ExecutionResult resultReadBy(Flux<ExecutionResult> events, Closure<?> action) {
        Stub(ExecutionResult) {
            isDataPresent() >> true
            getErrors() >> []
            getData() >> { action(); events }
        }
    }

    void "a POST request whose body arrives after its headers is answered with an error when the executor throws an Error"() {
        given:
        CompletableFuture<CloseableAvailableByteBody> buffered = new CompletableFuture<>()
        ByteBody byteBody = Stub(CloseableByteBody) {
            buffer() >> buffered
        }
        CloseableAvailableByteBody body = Stub(CloseableAvailableByteBody) {
            toByteArray() >> '{"query":"{ slow }"}'.getBytes(StandardCharsets.UTF_8)
        }
        def failing = new GraphQLController({ GraphQLRequest executed -> throw new AssertionError("unexpected") } as GraphQLExecutor,
                new JacksonGraphQLJsonSerializer(JsonMapper.createDefault()), httpConfiguration, new GraphQLExecutionConfiguration(), blocking)

        when:
        CompletionStage<HttpResponse<?>> response = failing.post(null, null, null, null, serverRequest(json('{"query":"{ slow }"}'), byteBody))
        buffered.complete(body)

        then:
        response.toCompletableFuture().get(1, TimeUnit.SECONDS).status() == HttpStatus.INTERNAL_SERVER_ERROR
    }

    void "a POST body that is buffered is read and executed"() {
        given:
        CloseableAvailableByteBody body = Mock(CloseableAvailableByteBody)
        ByteBody byteBody = Stub(CloseableByteBody) {
            buffer() >> CompletableFuture.completedFuture(body)
        }

        when:
        controller.post(null, null, null, null, serverRequest(json('{"query":"{ slow }"}'), byteBody))

        then:
        1 * body.toByteArray() >> '{"query":"{ slow }"}'.getBytes(StandardCharsets.UTF_8)
        0 * body.close()
        executions.size() == 1
    }

    void "the response of a POST request fails when its body cannot be copied"() {
        given:
        CompletableFuture<CloseableAvailableByteBody> buffered = new CompletableFuture<>()
        CloseableAvailableByteBody body = Stub(CloseableAvailableByteBody) {
            toByteArray() >> { throw new OutOfMemoryError("Java heap space") }
        }
        ByteBody byteBody = Stub(CloseableByteBody) {
            buffer() >> buffered
        }

        when:
        CompletionStage<?> response = controller.post(null, null, null, null, serverRequest(json('{"query":"{ slow }"}'), byteBody))
        buffered.complete(body)
        response.toCompletableFuture().get(1, TimeUnit.SECONDS)

        then:
        ExecutionException e = thrown()
        e.cause instanceof OutOfMemoryError
        executions.empty
    }

    void "a request for #accept is answered with an error when the executor throws an Error"() {
        given:
        httpConfiguration.sse.enabled = true
        def failing = new GraphQLController({ GraphQLRequest executed -> throw new NoClassDefFoundError("example/Executor") } as GraphQLExecutor,
                new JacksonGraphQLJsonSerializer(JsonMapper.createDefault()), httpConfiguration, new GraphQLExecutionConfiguration(), blocking)

        when:
        CompletionStage<HttpResponse<?>> response = failing.post(null, null, null, null, request)

        then:
        response.toCompletableFuture().get(1, TimeUnit.SECONDS).status() == HttpStatus.INTERNAL_SERVER_ERROR

        where:
        accept              | request
        "JSON"              | json('{"query":"{ slow }"}')
        "an event stream"   | eventStream('{"query":"{ slow }"}')
        "one or the other"  | eventStreamOrJson('{"query":"{ slow }"}')
    }

    void "a multipart request whose operation the blocking executor rejects is answered with an error"() {
        given:
        QueuedExecutor rejecting = new QueuedExecutor() {
            @Override
            void execute(Runnable command) {
                throw new RejectedExecutionException("The blocking executor is full")
            }
        }
        GraphQLController rejected = new GraphQLController(executor, new JacksonGraphQLJsonSerializer(JsonMapper.createDefault()),
                httpConfiguration, new GraphQLExecutionConfiguration(), rejecting)
        def parts = Sinks.many().unicast().<CompletedPart> onBackpressureBuffer()

        when:
        CompletionStage<HttpResponse<byte[]>> response = rejected.postMultipart(multipartBody(parts), multipartRequest())
        sendParts(parts)

        then: "the response completes with a server error, and the operation never starts"
        response.toCompletableFuture().get(5, TimeUnit.SECONDS).status() == HttpStatus.INTERNAL_SERVER_ERROR
        executions.empty
    }

    /**
     * A server request with the given body, which the controller buffers, delegating the rest to a request.
     */
    private static ServerHttpRequest<?> serverRequest(HttpRequest<?> request, ByteBody byteBody, Closure<?> whenAbandoned = null) {
        (ServerHttpRequest<?>) Proxy.newProxyInstance(GraphQLControllerCancellationSpec.classLoader, [ServerHttpRequest] as Class[],
                { Object proxy, Method method, Object[] args ->
                    if (method.name == "whenAbandoned" && whenAbandoned != null) {
                        whenAbandoned(args[0])
                        return ({ } as Runnable)
                    }
                    if (method.declaringClass == ServerHttpRequest) {
                        return method.name == "byteBody" ? byteBody : InvocationHandler.invokeDefault(proxy, method, args)
                    }
                    if (method.name == "getBody" && !args) {
                        // as a server request whose body no filter set: its body is its bytes
                        return Optional.empty()
                    }
                    return method.invoke(request, args)
                } as InvocationHandler)
    }

    private static HttpRequest<?> json(String body) {
        HttpRequest.POST("/graphql", body.getBytes(StandardCharsets.UTF_8)).contentType(MediaType.APPLICATION_JSON_TYPE)
    }

    private static HttpRequest<?> eventStream(String body) {
        json(body).accept(MediaType.TEXT_EVENT_STREAM_TYPE)
    }

    private static HttpRequest<?> eventStreamOrJson(String body) {
        json(body).accept(MediaType.APPLICATION_JSON_TYPE, MediaType.TEXT_EVENT_STREAM_TYPE)
    }

    private HttpRequest<?> multipartRequest() {
        httpConfiguration.multipart.enabled = true
        HttpRequest.POST("/graphql", new byte[0])
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true")
    }

    private static MultipartBody multipartBody(Sinks.Many<CompletedPart> parts) {
        { Subscriber<? super CompletedPart> subscriber -> parts.asFlux().subscribe(subscriber) } as MultipartBody
    }

    private static void sendParts(Sinks.Many<CompletedPart> parts) {
        parts.tryEmitNext(part("operations", '{"query":"mutation { slow }"}'))
        parts.tryEmitNext(part("map", '{}'))
        parts.tryEmitComplete()
    }

    private static CompletedPart part(String name, String content) {
        CompletedAttribute.create(new FormFieldMetadata(name, null, MediaType.APPLICATION_JSON_TYPE),
                ReadBufferFactory.getJdkFactory().adapt(content.getBytes(StandardCharsets.UTF_8)))
    }

    /**
     * Runs its tasks only when told to, so that a test can act between submitting and running.
     */
    static class QueuedExecutor extends AbstractExecutorService {

        final List<Runnable> tasks = []

        @Override
        void execute(Runnable command) {
            tasks << command
        }

        void runAll() {
            List<Runnable> queued = new ArrayList<>(tasks)
            tasks.clear()
            queued*.run()
        }

        @Override
        void shutdown() {
        }

        @Override
        List<Runnable> shutdownNow() {
            []
        }

        @Override
        boolean isShutdown() {
            false
        }

        @Override
        boolean isTerminated() {
            false
        }

        @Override
        boolean awaitTermination(long timeout, TimeUnit unit) {
            true
        }
    }

}
