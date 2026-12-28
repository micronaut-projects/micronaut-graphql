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
package io.micronaut.graphql.test

import graphql.ExecutionResult
import graphql.GraphQL
import graphql.GraphqlErrorBuilder
import graphql.execution.DataFetcherResult
import graphql.schema.DataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.core.propagation.PropagatedContextElement
import io.micronaut.core.type.Argument
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLInterceptor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.GraphQLRequestObserver
import io.micronaut.graphql.GraphQLRequestOutcome
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.RequestFilter
import io.micronaut.http.annotation.ServerFilter
import io.micronaut.http.context.ServerRequestContext
import io.micronaut.http.client.DefaultHttpClientConfiguration
import io.micronaut.http.client.HttpClient
import io.micronaut.json.JsonMapper
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Timeout
import spock.lang.Unroll
import spock.util.concurrent.PollingConditions

import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class GraphQLTesterSpec extends Specification {

    @Shared
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ["spec.name": "GraphQLTesterSpec", "graphql.execution.incremental.enabled": true])

    @Shared
    @AutoCleanup
    HttpClient client = server.applicationContext.createBean(HttpClient, server.URL)

    @Shared
    GraphQLTester inProcess = server.applicationContext.getBean(GraphQLTester)

    @Shared
    JsonMapper jsonMapper = server.applicationContext.getBean(JsonMapper)

    @Shared
    GraphQLTester overHttp = GraphQLTester.create(new HttpGraphQLTransport(client, "/graphql", jsonMapper), jsonMapper)

    @Unroll
    void "values of the data are navigated and converted #transport"() {
        when:
        def response = tester.document("{ books { title pages } first: books { title } }").execute()

        then:
        response.path("books[0].title").entity(String).isEqualTo("Excession").get() == "Excession"
        response.path("books[1]").entity(Book).isEqualTo(new Book("The Dispossessed", 387))
        response.path("books").entityList(Book).hasSize(2).contains(new Book("Excession", 451))
        response.path("books").path("[1].pages").entity(Integer).isEqualTo(387)
        response.path("first").entityList(Map).containsExactly([title: "Excession"], [title: "The Dispossessed"])
        response.path("books[2]").pathDoesNotExist()
        response.path("books[0].isbn").pathDoesNotExist()
        response.path("books[0]").hasValue()
        response.path("books").entity(Argument.listOf(Book)).get().size() == 2
        response.path("books").entityList(Argument.mapOf(String, Object)).contains([title: "Excession", pages: 451])

        where:
        transport   | tester
        "in process" | inProcess
        "over HTTP"  | overHttp
    }

    @Unroll
    void "a failed assertion says what was found #transport"() {
        given:
        def response = tester.document("{ books { title } }").execute()

        when:
        response.path("books[0].title").entity(String).isEqualTo("Excession!")

        then:
        AssertionError e = thrown()
        e.message == "Expected Excession! at 'books[0].title', but it is Excession"

        when:
        response.path("books").entityList(Book).hasSize(3)

        then:
        e = thrown()
        e.message.startsWith("Expected 3 elements at 'books', but there are 2")

        where:
        transport   | tester
        "in process" | inProcess
        "over HTTP"  | overHttp
    }

    void "a value that the JSON mapper converts to null fails the assertion, which names the path and the type"() {
        given: "a mapper that reads null from any value"
        JsonMapper toNull = Stub(JsonMapper) {
            writeValueToTree(_) >> { Object value -> jsonMapper.writeValueToTree(value) }
            readValueFromTree(_, _ as Argument) >> null
        }
        GraphQLTester tester = GraphQLTester.create(server.applicationContext.getBean(GraphQLExecutor), toNull)
        def response = tester.document("{ books { title } }").execute()

        when:
        response.path("books[0].title").entity(String)

        then:
        AssertionError e = thrown()
        e.message.contains("The value at 'books[0].title' is converted to null, and not to String")

        when:
        response.path("books").entityList(Book)

        then:
        e = thrown()
        e.message.contains("The value at 'books' is converted to null, and not to List<$Book.simpleName>")
    }

    @Unroll
    void "variables, the operation name and documents from the classpath #transport"() {
        expect:
        tester.documentName("books").operationName("Books").variable("min", 400).execute()
                .path("books").entityList(Book).containsExactly(new Book("Excession", 451))

        when:
        tester.documentName("missing")

        then:
        IllegalArgumentException e = thrown()
        e.message == "No document graphql-test/missing.graphql or .gql on the classpath"

        where:
        transport   | tester
        "in process" | inProcess
        "over HTTP"  | overHttp
    }

    @Unroll
    void "errors fail the access to data unless filtered or expected #transport"() {
        when:
        tester.document("{ books { title } partial }").execute().path("books")

        then:
        AssertionError e = thrown()
        e.message.contains("The response has errors that are neither filtered nor expected")
        e.message.contains("partial failed at partial")

        when:
        def response = tester.document("{ books { title } partial }").execute()

        then:
        response.errors().expect { it.message() == "partial failed" && it.pathString() == "partial" }
                .path("partial").valueIsNull()
        tester.document("{ partial }").execute().errors().filter { it.message().startsWith("partial") }.verify()

        when:
        tester.document("{ partial }").execute().errors().expect { it.message() == "other" }

        then:
        e = thrown()
        e.message.contains("No error matches; the errors are")

        when:
        tester.document("{ partial }").executeAndVerify()

        then:
        thrown(AssertionError)

        where:
        transport   | tester
        "in process" | inProcess
        "over HTTP"  | overHttp
    }

    @Unroll
    void "a request error has no data #transport"() {
        when:
        def response = tester.document("{ nope }").execute()

        then:
        response.errors().satisfy { errors ->
            assert errors.size() == 1
            assert errors[0].classification() == "ValidationError"
            assert errors[0].locations() == [[line: 1, column: 3]]
        }
        response.toMap().containsKey("data") == false
        response.path("books").pathDoesNotExist()

        where:
        transport   | tester
        "in process" | inProcess
        "over HTTP"  | overHttp
    }

    @Unroll
    void "a subscription gives a response per event #transport"() {
        when:
        def responses = tester.document("subscription { ticks }").executeSubscription().take(5)

        then:
        responses*.path("ticks")*.entity(Integer)*.get() == [1, 2, 3]

        when:
        def first = tester.document("subscription { ticks }").executeSubscription().take(1)

        then:
        first.size() == 1

        where:
        transport   | tester
        "in process" | inProcess
        "over HTTP"  | overHttp
    }

    @Unroll
    void "an operation that defers a fragment gives its initial result, then its incremental payload #transport"() {
        when:
        def responses = tester.document('{ books(minPages: 400) { title ... @defer { pages } } }').executeIncremental().take(5)

        then:
        responses.size() == 2
        responses[0].path("books[0].title").entity(String).isEqualTo("Excession")
        responses[0].toMap().hasNext == true
        responses[1].toMap() == [incremental: [[path: ["books", 0], data: [pages: 451]]], hasNext: false]

        when: "an operation that defers nothing"
        responses = tester.document('{ books(minPages: 400) { title } }').executeIncremental().take(5)

        then:
        responses*.toMap() == [[data: [books: [[title: "Excession"]]]]]

        where:
        transport   | tester
        "in process" | inProcess
        "over HTTP"  | overHttp
    }

    void "a response that is no stream is read as a whole result, and not as an incremental one: #kind"() {
        given:
        def broken = GraphQLTester.create(new HttpGraphQLTransport(client, "/incremental/" + kind, jsonMapper), jsonMapper)

        when:
        List<Map<String, Object>> answers = null
        Exception failure = null
        try {
            answers = broken.document("{ books { title } }").executeIncremental().take(5)*.toMap()
        } catch (IllegalStateException e) {
            failure = e
        }

        then:
        answers == responses
        failure?.message?.contains("The response is not a GraphQL response: " + status) == (responses == null ? true : null)

        where:
        kind         | responses                                        | status
        "nodata"     | null                                             | "500 Internal Server Error"
        "json"       | null                                             | "200 OK"
        "error/json" | [[errors: [[message: "down"]], hasNext: true]]   | null
        "whole"      | [[data: [books: [[title: "Excession"]]]]]        | null
        "error/whole" | null                                            | "500 Internal Server Error"
    }

    void "an index of a path must be a number"() {
        when:
        inProcess.document("{ books { title } }").execute().path("books[*].title")

        then:
        IllegalArgumentException e = thrown()
        e.message == "Invalid index [*] in the path: books[*].title"
    }

    @Unroll
    void "a subscription that is not executed gives one response with its errors #transport"() {
        when:
        def responses = tester.document("subscription { nope }").executeSubscription().take(5)

        then:
        responses.size() == 1
        responses[0].errors().expect { it.classification() == "ValidationError" }.path("ticks").pathDoesNotExist()

        where:
        transport   | tester
        "in process" | inProcess
        "over HTTP"  | overHttp
    }

    @Unroll
    void "a path must be read whole: #path"() {
        when:
        inProcess.document("{ books { title } }").execute().path(path)

        then:
        IllegalArgumentException e = thrown()
        e.message == "Invalid path: " + path

        where:
        path << ["books[0]title", "books..title", "books.", ".books", "books.[0]", "books]", "books[0"]
    }

    void "a request is sent as it was when it was built"() {
        given:
        def request = inProcess.document('query($min: Int) { books(minPages: $min) { title } }').variable("min", 400)
        def subscription = request.executeSubscription()

        when:
        request.variable("min", 0)

        then:
        subscription.take(1)[0].path("books").entityList(Map).hasSize(1)
    }

    void "a response that is not a GraphQL response fails the request"() {
        given:
        def wrongPath = GraphQLTester.create(new HttpGraphQLTransport(client, "/nope", jsonMapper), jsonMapper)

        when:
        wrongPath.document("{ books { title } }").executeAndVerify()

        then:
        IllegalStateException e = thrown()
        e.message.contains("Not Found")

        when:
        wrongPath.document("subscription { ticks }").executeSubscription().take(1)

        then:
        IllegalStateException streamed = thrown()
        streamed.message == "The response is not a GraphQL response: 404 Not Found"
    }

    void "a subscription that is not executed is sent once"() {
        given:
        def requests = server.applicationContext.getBean(RequestCounter)
        requests.count.set(0)

        when:
        def responses = overHttp.document("subscription { nope }").executeSubscription().take(5)

        then:
        responses.size() == 1
        requests.count.get() == 1
    }

    void "a synchronous data fetcher that takes longer than the timeout fails the request"() {
        when:
        inProcess.withTimeout(Duration.ofMillis(50)).document("{ blocking }").execute()

        then:
        AssertionError e = thrown()
        e.message == "No response within PT0.05S"
    }

    void "a request can have a timeout of any length"() {
        expect:
        inProcess.withTimeout(Duration.ofSeconds(Long.MAX_VALUE)).document("{ books { title } }").execute().path("books").hasValue()
    }

    void "a request runs in the propagated context of its caller"() {
        when:
        String value
        try (PropagatedContext.Scope ignored = PropagatedContext.getOrEmpty().plus(new Marker("bound")).propagate()) {
            value = inProcess.document("{ contextual }").execute().path("contextual").entity(String).get()
        }

        then:
        value == "bound"
    }

    void "a fetcher that takes longer than the timeout is interrupted"() {
        given:
        INTERRUPTED.set(new CountDownLatch(1))

        when:
        inProcess.withTimeout(Duration.ofMillis(50)).document("{ interruptible }").execute()

        then:
        thrown(AssertionError)
        INTERRUPTED.get().await(5, TimeUnit.SECONDS)
    }

    void "a stage that the transport returns after the timeout is cancelled"() {
        given: "a transport that returns its stage only after the request has timed out"
        def timedOut = new CountDownLatch(1)
        def late = new CompletableFuture<Map<String, Object>>()
        def transport = new GraphQLTransport() {
            @Override
            CompletionStage<Map<String, Object>> execute(GraphQLRequest request) {
                // waits without giving up on an interrupt, as a transport may
                while (true) {
                    try {
                        if (timedOut.await(10, TimeUnit.MILLISECONDS)) {
                            return late
                        }
                    } catch (InterruptedException ignored) {
                    }
                }
            }

            @Override
            Publisher<Map<String, Object>> executeSubscription(GraphQLRequest request) {
                throw new UnsupportedOperationException()
            }
        }
        def tester = GraphQLTester.create(transport, jsonMapper).withTimeout(Duration.ofMillis(50))

        when:
        tester.document("{ books { title } }").execute()

        then:
        thrown(AssertionError)

        when:
        timedOut.countDown()

        then:
        new PollingConditions(timeout: 5).eventually {
            assert late.isCancelled()
        }
    }

    @Unroll
    void "an error response whose body is not a GraphQL response fails the request: #body"() {
        given:
        def broken = GraphQLTester.create(new HttpGraphQLTransport(client, "/broken/" + kind, jsonMapper), jsonMapper)

        when:
        broken.document("{ books { title } }").executeAndVerify()

        then:
        IllegalStateException e = thrown()
        e.message == "The request failed: The response is not a GraphQL response: 500 Internal Server Error"

        when:
        broken.document("subscription { ticks }").executeSubscription().take(1)

        then:
        IllegalStateException streamed = thrown()
        streamed.message == "The response is not a GraphQL response: 500 Internal Server Error"

        where:
        kind      | body
        "empty"   | '{"errors":[]}'
        "data"    | '{"data":"unavailable"}'
        "message" | '{"errors":[{"code":1}]}'
    }

    void "with a client that gives an error status as a response, an error response is still held to what its body must be: #kind"() {
        given:
        def configuration = new DefaultHttpClientConfiguration()
        configuration.exceptionOnErrorStatus = false
        def lenientClient = HttpClient.create(server.URL, configuration)
        def broken = GraphQLTester.create(new HttpGraphQLTransport(lenientClient, "/broken/" + kind, jsonMapper), jsonMapper)

        when:
        Map<String, Object> answer = null
        Exception failure = null
        try {
            answer = broken.document("{ books { title } }").execute().toMap()
        } catch (IllegalStateException e) {
            failure = e
        }

        then:
        answer == response
        failure?.message == message

        cleanup:
        lenientClient.close()

        where:
        kind      | response                              | message
        "nodata"  | null                                  | "The request failed: The response is not a GraphQL response: 500 Internal Server Error"
        "empty"   | null                                  | "The request failed: The response is not a GraphQL response: 500 Internal Server Error"
        "graphql" | [errors: [[message: "down"]]]         | null
    }

    void "with a client that gives an error status as a response, a status that HttpStatus does not name is read: #kind"() {
        given:
        def configuration = new DefaultHttpClientConfiguration()
        configuration.exceptionOnErrorStatus = false
        def lenientClient = HttpClient.create(server.URL, configuration)
        def custom = GraphQLTester.create(new HttpGraphQLTransport(lenientClient, "/broken/custom/" + kind, jsonMapper), jsonMapper)

        when:
        Map<String, Object> answer = null
        Exception failure = null
        try {
            answer = custom.document("{ books { title } }").execute().toMap()
        } catch (IllegalStateException e) {
            failure = e
        }

        then:
        answer == response
        failure == null ? message == null : failure.message.startsWith(message)

        cleanup:
        lenientClient.close()

        where:
        kind      | response                      | message
        "graphql" | [errors: [[message: "down"]]] | null
        "nodata"  | null                          | "The request failed: The response is not a GraphQL response: 599"
    }

    @Timeout(30)
    void "a result that fails to convert with an error fails the response at once"() {
        given:
        AssertionError broken = new AssertionError("broken result")
        ExecutionResult result = Stub(ExecutionResult) {
            toSpecification() >> { throw broken }
        }
        GraphQLExecutor executor = { GraphQLRequest request -> CompletableFuture.completedFuture(result) } as GraphQLExecutor
        def tester = GraphQLTester.create(new ExecutorGraphQLTransport(executor), jsonMapper)

        when:
        tester.document("{ books { title } }").execute()

        then: "the error of the conversion is thrown, rather than the response waiting for its timeout"
        Throwable failure = thrown()
        failure.is(broken) || failure.cause.is(broken)
    }

    void "an executor whose stage does not support toCompletableFuture() still answers in process"() {
        given:
        def result = ExecutionResult.newExecutionResult().data([books: []]).build()
        GraphQLExecutor executor = { GraphQLRequest request -> withoutFuture(CompletableFuture.completedFuture(result)) } as GraphQLExecutor
        def tester = GraphQLTester.create(new ExecutorGraphQLTransport(executor), jsonMapper)

        expect:
        tester.document("{ books { title } }").execute().toMap() == [data: [books: []]]
    }

    void "a persisted subscription named by its hash alone is not executed for a single response"() {
        given:
        String subscription = "subscription { ticks }"
        File manifest = File.createTempFile("manifest", ".json")
        manifest.deleteOnExit()
        manifest.text = jsonMapper.writeValueAsString([(sha256(subscription)): subscription])
        def context = ApplicationContext.run(["spec.name"                            : "GraphQLTesterSpec",
                                              "graphql.persisted-documents.enabled"  : true,
                                              "graphql.persisted-documents.manifests": ["file:" + manifest.absolutePath]])
        def tester = context.getBean(GraphQLTester)

        when:
        def response = tester.document("").extension("persistedQuery", [version: 1, sha256Hash: sha256(subscription)]).execute()

        then:
        response.errors().satisfy { errors ->
            assert errors*.message() == ["This request cannot execute a subscription operation"]
        }
        !response.toMap().containsKey("data")

        cleanup:
        context?.close()
    }

    void "a request that names a persisted document by its identifier executes it over HTTP"() {
        given:
        File manifest = File.createTempFile("manifest", ".json")
        manifest.deleteOnExit()
        manifest.text = jsonMapper.writeValueAsString([books: "{ books { title } }", ticks: "subscription { ticks }"])
        def persisted = ApplicationContext.run(EmbeddedServer, ["spec.name"                            : "GraphQLTesterSpec",
                                                                "graphql.http.sse.enabled"             : true,
                                                                "graphql.persisted-documents.enabled"  : true,
                                                                "graphql.persisted-documents.manifests": ["file:" + manifest.absolutePath]])
        def persistedClient = persisted.applicationContext.createBean(HttpClient, persisted.URL)
        def transport = new HttpGraphQLTransport(persistedClient, "/graphql", jsonMapper)

        when: "as JSON"
        def response = transport.execute(GraphQLRequest.builder("").documentId("books").build()).toCompletableFuture().get(10, TimeUnit.SECONDS)

        then:
        response == [data: [books: [[title: "Excession"], [title: "The Dispossessed"]]]]

        when: "with a tester"
        def named = GraphQLTester.create(transport, jsonMapper).documentId("books").execute()

        then:
        named.path("books[1].title").entity(String).isEqualTo("The Dispossessed")

        when: "as a stream of server-sent events"
        def events = Flux.from(transport.executeSubscription(GraphQLRequest.builder("").documentId("ticks").build()))
                .take(1).collectList().block(Duration.ofSeconds(10))

        then:
        events.size() == 1
        events[0].data.ticks != null

        cleanup:
        persistedClient?.close()
        persisted?.close()
        manifest?.delete()
    }

    void "a stream that ends before its complete event fails the subscription, unless it was cancelled first"() {
        given:
        def truncated = GraphQLTester.create(new HttpGraphQLTransport(client, "/status/truncated", jsonMapper), jsonMapper)

        when:
        truncated.document("subscription { ticks }").executeSubscription().take(2)

        then:
        IllegalStateException e = thrown()
        e.message == "The stream of events ended before its complete event: results may be missing"

        expect: "the response asked for, which came before the end"
        truncated.document("subscription { ticks }").executeSubscription().take(1).size() == 1
    }

    void "an incremental response with an error status fails the request, whether or not the client raises an error: #raises #kind"() {
        given:
        def configuration = new DefaultHttpClientConfiguration()
        configuration.exceptionOnErrorStatus = raises
        def errorClient = HttpClient.create(server.URL, configuration)
        def incremental = GraphQLTester.create(new HttpGraphQLTransport(errorClient, "/incremental/error/" + kind, jsonMapper), jsonMapper)

        when:
        incremental.document("{ books { title } }").execute()

        then:
        IllegalStateException e = thrown()
        e.message == "The request failed: " + INCREMENTAL

        cleanup:
        errorClient.close()

        where:
        [raises, kind] << [[true, false], ["json", "multipart"]].combinations()
    }

    private static String sha256(String document) {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(document.getBytes("UTF-8")))
    }

    /**
     * A stage, and the stages made from it, whose toCompletableFuture() is not supported.
     */
    private static CompletionStage withoutFuture(CompletionStage delegate) {
        return (CompletionStage) java.lang.reflect.Proxy.newProxyInstance(CompletionStage.classLoader, [CompletionStage] as Class[],
                { proxy, java.lang.reflect.Method method, Object[] args ->
                    if (method.name == "toCompletableFuture") {
                        throw new UnsupportedOperationException()
                    }
                    def value = method.invoke(delegate, args)
                    return value instanceof CompletionStage ? withoutFuture(value) : value
                } as java.lang.reflect.InvocationHandler)
    }

    void "a successful response whose body is not a GraphQL response fails the request"() {
        given: "an endpoint that answers 200 with a body of its own, as a health endpoint does"
        def status = GraphQLTester.create(new HttpGraphQLTransport(client, "/status", jsonMapper), jsonMapper)

        when:
        status.document("{ books { title } }").executeAndVerify()

        then:
        IllegalStateException e = thrown()
        e.message == "The request failed: The response is not a GraphQL response: 200 OK"

        when:
        status.document("subscription { ticks }").executeSubscription().take(1)

        then:
        IllegalStateException streamed = thrown()
        streamed.message == "The response is not a GraphQL response: 200 OK"
    }

    void "an event stream whose event is not a GraphQL result fails the subscription"() {
        given: "an endpoint that streams a body of its own, as a health endpoint does"
        def status = GraphQLTester.create(new HttpGraphQLTransport(client, "/status/stream", jsonMapper), jsonMapper)

        when:
        status.document("subscription { ticks }").executeSubscription().take(1)

        then:
        IllegalStateException streamed = thrown()
        streamed.message == "The response is not a GraphQL response: 200 OK"
    }

    void "interrupting the caller while it waits stops the request and keeps the interrupt"() {
        given:
        INTERRUPTED.set(new CountDownLatch(1))
        FETCHING.set(new CountDownLatch(1))
        def failure = new AtomicReference<Throwable>()
        def stillInterrupted = new AtomicReference<Boolean>()
        def caller = Thread.start {
            try {
                inProcess.withTimeout(Duration.ofSeconds(30)).document("{ interruptible }").execute()
            } catch (Throwable e) {
                failure.set(e)
            } finally {
                stillInterrupted.set(Thread.currentThread().isInterrupted())
            }
        }

        when:
        boolean fetching = FETCHING.get().await(5, TimeUnit.SECONDS)
        caller.interrupt()
        caller.join(5000)

        then:
        fetching
        !caller.alive
        failure.get() instanceof AssertionError
        failure.get().message == "Interrupted while waiting for a response"
        stillInterrupted.get()
        INTERRUPTED.get().await(5, TimeUnit.SECONDS)
    }

    void "a request that times out cancels the execution it waited for"() {
        given:
        def outcomes = server.applicationContext.getBean(Outcomes)
        outcomes.byDocument.remove("{ hanging }")

        when: "a resolver whose result never completes"
        inProcess.withTimeout(Duration.ofMillis(50)).document("{ hanging }").execute()

        then:
        AssertionError e = thrown()
        e.message == "No response within PT0.05S"

        and: "the execution is cancelled, not left running"
        new PollingConditions(timeout: 5).eventually {
            assert outcomes.byDocument["{ hanging }"] == GraphQLRequestOutcome.CANCELLED
        }
    }

    void "a response that does not come in time fails"() {
        when:
        inProcess.withTimeout(Duration.ofMillis(50)).document("{ slow }").execute()

        then:
        AssertionError e = thrown()
        e.message == "No response within PT0.05S"
    }

    void "a negative index or null path is rejected and error paths with null segments are preserved"() {
        when:
        inProcess.document("{ books { title } }").execute().path("books[-1].title")

        then:
        IllegalArgumentException negative = thrown()
        negative.message == "Invalid index [-1] in the path: books[-1].title"

        when:
        inProcess.document("{ books { title } }").execute().path(null)

        then:
        IllegalArgumentException nullPath = thrown()
        nullPath.message == "Invalid path: null"

        when:
        def error = new ResponseError("boom", ["books", null, 0], [[line: 1, column: 2]], [classification: "DataFetchingException"])

        then:
        error.pathString() == "books.null[0]"
        error.path() == ["books", null, 0]

        when:
        def mutablePath = ["a"]
        def mutableLocations = [[line: 1, column: 1]]
        def mutableExt = [classification: "Test"]
        def copied = new ResponseError("m", mutablePath, mutableLocations, mutableExt)
        mutablePath.add("b")
        mutableLocations[0].put("line", 99)
        mutableExt.put("classification", "Changed")

        then:
        copied.path() == ["a"]
        copied.locations() == [[line: 1, column: 1]]
        copied.classification() == "Test"
    }

    void "the maps and lists nested in the extensions of an error are copied and cannot be changed"() {
        given:
        def detail = [field: "title", codes: ["A"]]
        def errors = [detail]
        def error = new ResponseError("m", null, [], [classification: "Test", errors: errors])

        when: "the caller changes what it passed"
        detail.put("field", "changed")
        detail.codes.add("B")
        errors.add([field: "other"])

        then:
        error.extensions() == [classification: "Test", errors: [[field: "title", codes: ["A"]]]]

        when:
        ((Map) ((List) error.extensions().errors)[0]).put("field", "changed")

        then:
        thrown(UnsupportedOperationException)

        when:
        ((List) ((Map) ((List) error.extensions().errors)[0]).codes).add("B")

        then:
        thrown(UnsupportedOperationException)
    }

    void "a stage that cannot be cancelled, such as a minimal stage, still fails the request in time"() {
        given:
        def pending = new CompletableFuture<Map<String, Object>>()
        def tester = GraphQLTester.create(new GraphQLTransport() {
            @Override CompletionStage<Map<String, Object>> execute(GraphQLRequest request) { pending.minimalCompletionStage() }
            @Override Publisher<Map<String, Object>> executeSubscription(GraphQLRequest request) { Flux.never() }
        }, jsonMapper).withTimeout(Duration.ofMillis(50))

        when:
        tester.document("{ books { title } }").execute()

        then:
        AssertionError timedOut = thrown()
        timedOut.message == "No response within PT0.05S"

        when: "the caller is interrupted once the minimal stage is dispatched, while it waits"
        def registered = new CountDownLatch(1)
        def signalling = GraphQLTester.create(new GraphQLTransport() {
            @Override CompletionStage<Map<String, Object>> execute(GraphQLRequest request) {
                new SignallingStage<Map<String, Object>>(pending.minimalCompletionStage() as CompletableFuture, registered)
            }
            @Override Publisher<Map<String, Object>> executeSubscription(GraphQLRequest request) { Flux.never() }
        }, jsonMapper).withTimeout(Duration.ofSeconds(30))
        def failure = new AtomicReference<Throwable>()
        def stillInterrupted = new AtomicReference<Boolean>()
        def caller = Thread.start {
            try {
                signalling.document("{ books { title } }").execute()
            } catch (Throwable e) {
                failure.set(e)
            } finally {
                stillInterrupted.set(Thread.currentThread().isInterrupted())
            }
        }
        registered.await(5, TimeUnit.SECONDS)
        caller.interrupt()
        caller.join(5000)

        then: "cancelling the stage, which a minimal stage refuses, does not stop the request from failing"
        !caller.alive
        failure.get() instanceof AssertionError
        failure.get().message == "Interrupted while waiting for a response"
        stillInterrupted.get()
    }

    void "a publisher that waits in subscribe() until it is cancelled, whatever interrupts it, is cancelled when no response comes in time"() {
        given:
        def cancelled = new CountDownLatch(1)
        def returned = new CountDownLatch(1)
        Publisher<Map<String, Object>> waiting = { Subscriber<? super Map<String, Object>> subscriber ->
            subscriber.onSubscribe(new org.reactivestreams.Subscription() {
                @Override void request(long n) {}
                @Override void cancel() { cancelled.countDown() }
            })
            // waits for the cancellation, even when it is interrupted
            while (true) {
                try {
                    if (cancelled.await(10, TimeUnit.SECONDS)) {
                        break
                    }
                } catch (InterruptedException ignored) {
                }
            }
            returned.countDown()
        } as Publisher<Map<String, Object>>
        def tester = GraphQLTester.create(new GraphQLTransport() {
            @Override CompletionStage<Map<String, Object>> execute(GraphQLRequest request) { new CompletableFuture<>() }
            @Override Publisher<Map<String, Object>> executeSubscription(GraphQLRequest request) { waiting }
        }, jsonMapper).withTimeout(Duration.ofMillis(100))

        when:
        tester.document("subscription { ticks }").executeSubscription().take(1)

        then:
        AssertionError timedOut = thrown()
        timedOut.message == "No response within PT0.1S"
        cancelled.await(5, TimeUnit.SECONDS)
        returned.await(5, TimeUnit.SECONDS)
    }

    void "custom transport stages without toCompletableFuture support do not fail cancellation"() {
        given:
        def stage = new CompletionStage<Map<String, Object>>() {
            @Override CompletionStage<Map<String, Object>> whenComplete(java.util.function.BiConsumer<? super Map<String, Object>, ? super Throwable> action) { this }
            @Override CompletableFuture<Map<String, Object>> toCompletableFuture() { throw new UnsupportedOperationException() }
            @Override <U> CompletionStage<U> thenApply(java.util.function.Function<? super Map<String, Object>, ? extends U> fn) { null }
            @Override <U> CompletionStage<U> thenApplyAsync(java.util.function.Function<? super Map<String, Object>, ? extends U> fn) { null }
            @Override <U> CompletionStage<U> thenApplyAsync(java.util.function.Function<? super Map<String, Object>, ? extends U> fn, java.util.concurrent.Executor executor) { null }
            @Override CompletionStage<Void> thenAccept(java.util.function.Consumer<? super Map<String, Object>> action) { null }
            @Override CompletionStage<Void> thenAcceptAsync(java.util.function.Consumer<? super Map<String, Object>> action) { null }
            @Override CompletionStage<Void> thenAcceptAsync(java.util.function.Consumer<? super Map<String, Object>> action, java.util.concurrent.Executor executor) { null }
            @Override CompletionStage<Void> thenRun(Runnable action) { null }
            @Override CompletionStage<Void> thenRunAsync(Runnable action) { null }
            @Override CompletionStage<Void> thenRunAsync(Runnable action, java.util.concurrent.Executor executor) { null }
            @Override <U, V> CompletionStage<V> thenCombine(CompletionStage<? extends U> other, java.util.function.BiFunction<? super Map<String, Object>, ? super U, ? extends V> fn) { null }
            @Override <U, V> CompletionStage<V> thenCombineAsync(CompletionStage<? extends U> other, java.util.function.BiFunction<? super Map<String, Object>, ? super U, ? extends V> fn) { null }
            @Override <U, V> CompletionStage<V> thenCombineAsync(CompletionStage<? extends U> other, java.util.function.BiFunction<? super Map<String, Object>, ? super U, ? extends V> fn, java.util.concurrent.Executor executor) { null }
            @Override <U> CompletionStage<Void> thenAcceptBoth(CompletionStage<? extends U> other, java.util.function.BiConsumer<? super Map<String, Object>, ? super U> action) { null }
            @Override <U> CompletionStage<Void> thenAcceptBothAsync(CompletionStage<? extends U> other, java.util.function.BiConsumer<? super Map<String, Object>, ? super U> action) { null }
            @Override <U> CompletionStage<Void> thenAcceptBothAsync(CompletionStage<? extends U> other, java.util.function.BiConsumer<? super Map<String, Object>, ? super U> action, java.util.concurrent.Executor executor) { null }
            @Override CompletionStage<Void> runAfterBoth(CompletionStage<?> other, Runnable action) { null }
            @Override CompletionStage<Void> runAfterBothAsync(CompletionStage<?> other, Runnable action) { null }
            @Override CompletionStage<Void> runAfterBothAsync(CompletionStage<?> other, Runnable action, java.util.concurrent.Executor executor) { null }
            @Override <U> CompletionStage<U> applyToEither(CompletionStage<? extends Map<String, Object>> other, java.util.function.Function<? super Map<String, Object>, U> fn) { null }
            @Override <U> CompletionStage<U> applyToEitherAsync(CompletionStage<? extends Map<String, Object>> other, java.util.function.Function<? super Map<String, Object>, U> fn) { null }
            @Override <U> CompletionStage<U> applyToEitherAsync(CompletionStage<? extends Map<String, Object>> other, java.util.function.Function<? super Map<String, Object>, U> fn, java.util.concurrent.Executor executor) { null }
            @Override CompletionStage<Void> acceptEither(CompletionStage<? extends Map<String, Object>> other, java.util.function.Consumer<? super Map<String, Object>> action) { null }
            @Override CompletionStage<Void> acceptEitherAsync(CompletionStage<? extends Map<String, Object>> other, java.util.function.Consumer<? super Map<String, Object>> action) { null }
            @Override CompletionStage<Void> acceptEitherAsync(CompletionStage<? extends Map<String, Object>> other, java.util.function.Consumer<? super Map<String, Object>> action, java.util.concurrent.Executor executor) { null }
            @Override CompletionStage<Void> runAfterEither(CompletionStage<?> other, Runnable action) { null }
            @Override CompletionStage<Void> runAfterEitherAsync(CompletionStage<?> other, Runnable action) { null }
            @Override CompletionStage<Void> runAfterEitherAsync(CompletionStage<?> other, Runnable action, java.util.concurrent.Executor executor) { null }
            @Override <U> CompletionStage<U> thenCompose(java.util.function.Function<? super Map<String, Object>, ? extends CompletionStage<U>> fn) { null }
            @Override <U> CompletionStage<U> thenComposeAsync(java.util.function.Function<? super Map<String, Object>, ? extends CompletionStage<U>> fn) { null }
            @Override <U> CompletionStage<U> thenComposeAsync(java.util.function.Function<? super Map<String, Object>, ? extends CompletionStage<U>> fn, java.util.concurrent.Executor executor) { null }
            @Override <U> CompletionStage<U> handle(java.util.function.BiFunction<? super Map<String, Object>, Throwable, ? extends U> fn) { null }
            @Override <U> CompletionStage<U> handleAsync(java.util.function.BiFunction<? super Map<String, Object>, Throwable, ? extends U> fn) { null }
            @Override <U> CompletionStage<U> handleAsync(java.util.function.BiFunction<? super Map<String, Object>, Throwable, ? extends U> fn, java.util.concurrent.Executor executor) { null }
            @Override CompletionStage<Map<String, Object>> whenCompleteAsync(java.util.function.BiConsumer<? super Map<String, Object>, ? super Throwable> action) { null }
            @Override CompletionStage<Map<String, Object>> whenCompleteAsync(java.util.function.BiConsumer<? super Map<String, Object>, ? super Throwable> action, java.util.concurrent.Executor executor) { null }
            @Override CompletionStage<Map<String, Object>> exceptionally(java.util.function.Function<Throwable, ? extends Map<String, Object>> fn) { null }
        }
        def tester = GraphQLTester.create(new GraphQLTransport() {
            @Override CompletionStage<Map<String, Object>> execute(GraphQLRequest request) { stage }
            @Override Publisher<Map<String, Object>> executeSubscription(GraphQLRequest request) { Flux.never() }
        }, jsonMapper).withTimeout(Duration.ofMillis(50))

        when:
        tester.document("{ books { title } }").execute()

        then:
        AssertionError e = thrown()
        e.message == "No response within PT0.05S"

        when:
        tester.document("subscription { ticks }").executeSubscription().take(1)

        then:
        AssertionError subTimeout = thrown()
        subTimeout.message == "No response within PT0.05S"
    }

    void "headers are sent over HTTP for queries and subscriptions"() {
        given:
        def requests = server.applicationContext.getBean(RequestCounter)
        requests.lastHeaders.clear()

        when:
        overHttp.document("{ books { title } }")
                .header("X-Test-Header", "alpha")
                .headers(["X-Second-Header": "beta"])
                .executeAndVerify()

        then:
        requests.lastHeaders["X-Test-Header"] == "alpha"
        requests.lastHeaders["X-Second-Header"] == "beta"

        when:
        requests.lastHeaders.clear()
        def sub = overHttp.document("subscription { ticks }")
                .header("X-Sub-Header", "gamma")
                .executeSubscription()
                .take(1)

        then:
        sub.size() == 1
        requests.lastHeaders["X-Sub-Header"] == "gamma"
    }

    void "a tester sends its headers with each request, which can replace them, whatever their case"() {
        given:
        def requests = server.applicationContext.getBean(RequestCounter)
        requests.lastHeaders.clear()
        def tester = overHttp.withHeader("X-Test-Header", "alpha").withHeaders(["X-Second-Header": "beta"])

        when:
        tester.document("{ books { title } }").executeAndVerify()

        then:
        requests.lastHeaders["X-Test-Header"] == "alpha"
        requests.lastHeaders["X-Second-Header"] == "beta"

        when: "a request has one of them"
        requests.allHeaders.clear()
        tester.document("{ books { title } }").header("x-test-header", "gamma").executeAndVerify()

        then: "it is sent once"
        requests.allHeaders.findAll { it.key.equalsIgnoreCase("X-Test-Header") }*.value == [["gamma"]]
        requests.allHeaders.findAll { it.key.equalsIgnoreCase("X-Second-Header") }*.value == [["beta"]]

        when: "in process, and with a tester made from this one"
        def response = inProcess.withHeader("X-Tenant", "acme").withHeader("x-tenant", "umbrella").withTimeout(Duration.ofSeconds(5))
                .document("{ tenant }").execute()

        then:
        response.path("tenant").entity(String).isEqualTo("umbrella")

        and: "the tester that it was made from is left as it was"
        inProcess.document("{ tenant }").execute().path("tenant").entity(String).isEqualTo("none")
    }

    void "a timeout must be positive: #timeout"() {
        when:
        inProcess.withTimeout(timeout)

        then:
        IllegalArgumentException e = thrown()
        e.message == "timeout must be positive: " + timeout

        where:
        timeout << [Duration.ZERO, Duration.ofSeconds(-1)]
    }

    void "headers are carried in process, on an HTTP request that interceptors and resolvers read"() {
        when:
        def response = inProcess.document("{ tenant header(name: \"X-Test-Header\") }")
                .header("X-Tenant", "acme")
                .header("X-Test-Header", "alpha")
                .execute()

        then:
        response.path("tenant").entity(String).isEqualTo("acme")
        response.path("header").entity(String).isEqualTo("alpha")

        when: "a request without headers"
        def plain = inProcess.document("{ tenant header(name: \"X-Test-Header\") }").execute()

        then: "has no HTTP request, as one executed programmatically"
        plain.path("tenant").entity(String).isEqualTo("none")
        plain.path("header").valueIsNull()

        when: "a subscription"
        def events = inProcess.document("subscription { tenant }").header("X-Tenant", "acme").executeSubscription().take(1)

        then:
        events[0].path("tenant").entity(String).isEqualTo("acme")
    }

    void "a transport that cannot send headers fails the request rather than dropping them"() {
        given:
        def tester = GraphQLTester.create(new GraphQLTransport() {
            @Override CompletionStage<Map<String, Object>> execute(GraphQLRequest request) { CompletableFuture.completedFuture([data: [books: []]]) }
            @Override Publisher<Map<String, Object>> executeSubscription(GraphQLRequest request) { Flux.just([data: [ticks: 1]]) }
        }, jsonMapper)

        when:
        tester.document("{ books { title } }").header("X-Tenant", "acme").execute()

        then:
        IllegalStateException e = thrown()
        e.cause instanceof UnsupportedOperationException
        e.message.endsWith("cannot send headers, so the request is not sent without [X-Tenant]")

        when:
        tester.document("subscription { ticks }").header("X-Tenant", "acme").executeSubscription().take(1)

        then:
        UnsupportedOperationException streamed = thrown()
        streamed.message.endsWith("cannot send headers, so the request is not sent without [X-Tenant]")

        expect: "without headers, it is sent"
        tester.document("{ books { title } }").execute().path("books").entityList(Book).hasSize(0)
    }

    void "a request runs as the user of the tester, the principal of its HTTP request"() {
        given:
        def alice = new java.security.Principal() {
            @Override String getName() { "alice" }
        }

        when:
        def response = inProcess.withUser(alice).document("{ user current }").execute()

        then:
        response.path("user").entity(String).isEqualTo("alice")
        response.path("current").entity(String).isEqualTo("alice")

        when: "the tester it was made from"
        def anonymous = inProcess.document("{ user current }").execute()

        then: "runs requests without a user"
        anonymous.path("user").valueIsNull()
        anonymous.path("current").valueIsNull()

        when: "a subscription"
        def events = inProcess.withUser(alice).withTimeout(Duration.ofSeconds(10)).document("subscription { user }").executeSubscription().take(1)

        then:
        events[0].path("user").entity(String).isEqualTo("alice")
    }

    void "a user cannot be given to a request over HTTP, which sends credentials instead"() {
        given:
        def alice = new java.security.Principal() {
            @Override String getName() { "alice" }
        }

        when:
        overHttp.withUser(alice).document("{ books { title } }").execute()

        then:
        IllegalStateException e = thrown()
        e.cause instanceof UnsupportedOperationException
        e.message.endsWith("cannot run a request as a user: send the credentials of the user, such as an Authorization header, with header(name, value)")

        when:
        overHttp.withUser(alice).document("subscription { ticks }").executeSubscription().take(1)

        then:
        UnsupportedOperationException streamed = thrown()
        streamed.message.endsWith("cannot run a request as a user: send the credentials of the user, such as an Authorization header, with header(name, value)")
    }

    void "a user with roles needs Micronaut Security, which makes the Authentication"() {
        when:
        inProcess.withUser("alice", "ADMIN")

        then:
        IllegalStateException e = thrown()
        e.message == "withUser(name, roles) gives the user an Authentication of Micronaut Security, which is not on the classpath: pass a Principal to withUser(Principal) instead"
    }

    @Unroll
    void "a subscription run with execute() fails, pointing at executeSubscription() #transport"() {
        when:
        tester.document("subscription { ticks }").execute()

        then:
        IllegalStateException e = thrown()
        e.message == "The operation is a subscription: run it with executeSubscription(), which gives its responses"

        when: "the operation name picks the subscription of a document"
        tester.document("query Books { books { title } } subscription Ticks { ticks }").operationName("Ticks").executeAndVerify()

        then:
        e = thrown()
        e.message == "The operation is a subscription: run it with executeSubscription(), which gives its responses"

        expect: "the query of the same document runs"
        tester.document("query Books { books { title } } subscription Ticks { ticks }").operationName("Books")
                .execute().path("books").entityList(Book).hasSize(2)

        where:
        transport    | tester
        "in process" | inProcess
        "over HTTP"  | overHttp
    }

    @Unroll
    void "an incremental response over HTTP fails the request with a clear message: #kind"() {
        given: "an endpoint that answers as a server that supports @defer does"
        def incremental = GraphQLTester.create(new HttpGraphQLTransport(client, "/incremental/" + kind, jsonMapper), jsonMapper)

        when:
        incremental.document("{ books { title ... @defer { pages } } }").execute()

        then:
        IllegalStateException e = thrown()
        e.message == "The request failed: " + INCREMENTAL

        when:
        incremental.document("subscription { ticks }").executeSubscription().take(1)

        then:
        IllegalStateException streamed = thrown()
        streamed.message == INCREMENTAL

        where:
        kind << ["multipart", "json"]
    }

    static final String INCREMENTAL = "The response is an incremental delivery response, of a document with @defer or @stream, " +
            "which execute() and executeSubscription() do not read: run it with executeIncremental(), or without them"

    static final AtomicReference<CountDownLatch> INTERRUPTED = new AtomicReference<>(new CountDownLatch(1))
    static final AtomicReference<CountDownLatch> FETCHING = new AtomicReference<>(new CountDownLatch(1))

    static record Marker(String value) implements PropagatedContextElement {
    }

    /**
     * A stage that cannot be cancelled, as the minimal stage it delegates to, and that signals
     * once the tester has registered for its completion.
     */
    static class SignallingStage<T> implements CompletionStage<T>, java.util.concurrent.Future<T> {
        @Delegate(interfaces = false)
        final CompletableFuture<T> minimal
        final CountDownLatch registered

        SignallingStage(CompletableFuture<T> minimal, CountDownLatch registered) {
            this.minimal = minimal
            this.registered = registered
        }

        @Override
        CompletableFuture<T> whenComplete(java.util.function.BiConsumer<? super T, ? super Throwable> action) {
            CompletableFuture<T> result = minimal.whenComplete(action)
            registered.countDown()
            return result
        }
    }

    @Controller("/broken")
    @Requires(property = "spec.name", value = "GraphQLTesterSpec")
    static class BrokenEndpoint {
        @Post(value = "/{kind}", consumes = MediaType.ALL, produces = MediaType.ALL)
        HttpResponse<String> broken(String kind) {
            String body = [empty: '{"errors":[]}', data: '{"data":"unavailable"}', message: '{"errors":[{"code":1}]}',
                           nodata: '{"data":null}', graphql: '{"errors":[{"message":"down"}]}'][kind]
            return HttpResponse.serverError(body).contentType(MediaType.APPLICATION_JSON_TYPE)
        }

        @Post(value = "/custom/{kind}", consumes = MediaType.ALL, produces = MediaType.ALL)
        HttpResponse<String> custom(String kind) {
            String body = [nodata: '{"data":null}', graphql: '{"errors":[{"message":"down"}]}'][kind]
            return HttpResponse.<String>status(599, "Custom").body(body).contentType(MediaType.APPLICATION_JSON_TYPE)
        }
    }

    @Controller("/incremental")
    @Requires(property = "spec.name", value = "GraphQLTesterSpec")
    static class IncrementalEndpoint {
        @Post(value = "/multipart", consumes = MediaType.ALL, produces = MediaType.ALL)
        HttpResponse<String> multipart() {
            String part = "\r\n---\r\nContent-Type: application/json; charset=utf-8\r\n\r\n"
            String body = part + '{"data":{"books":[{"title":"Excession"}]},"pending":[{"id":"0","path":["books",0]}],"hasNext":true}' +
                    part + '{"incremental":[{"id":"0","data":{"pages":451}}],"completed":[{"id":"0"}],"hasNext":false}' +
                    "\r\n-----\r\n"
            return HttpResponse.ok(body).contentType(MediaType.of('multipart/mixed; boundary="-"; deferSpec=20220824'))
        }

        @Post(value = "/error/{kind}", consumes = MediaType.ALL, produces = MediaType.ALL)
        HttpResponse<String> error(String kind) {
            if (kind == "whole") {
                return HttpResponse.serverError('{"data":{"books":[]}}').contentType(MediaType.APPLICATION_JSON_TYPE)
            }
            String result = '{"errors":[{"message":"down"}],"hasNext":true}'
            return kind == "json"
                    ? HttpResponse.serverError(result).contentType(MediaType.APPLICATION_JSON_TYPE)
                    : HttpResponse.serverError("\r\n---\r\nContent-Type: application/json\r\n\r\n" + result + "\r\n-----\r\n")
                            .contentType(MediaType.of('multipart/mixed; boundary="-"'))
        }

        @Post(value = "/whole", consumes = MediaType.ALL, produces = MediaType.ALL)
        HttpResponse<String> whole() {
            return HttpResponse.ok('{"data":{"books":[{"title":"Excession"}]}}').contentType(MediaType.APPLICATION_JSON_TYPE)
        }

        @Post(value = "/nodata", consumes = MediaType.ALL, produces = MediaType.ALL)
        HttpResponse<String> nodata() {
            return HttpResponse.serverError('{"hasNext":false}').contentType(MediaType.APPLICATION_JSON_TYPE)
        }

        @Post(value = "/json", consumes = MediaType.ALL, produces = MediaType.ALL)
        HttpResponse<String> json() {
            return HttpResponse.ok('{"data":{"books":[{"title":"Excession"}]},"pending":[{"id":"0","path":["books",0]}],"hasNext":true}')
                    .contentType(MediaType.APPLICATION_JSON_TYPE)
        }
    }

    @Controller("/status")
    @Requires(property = "spec.name", value = "GraphQLTesterSpec")
    static class StatusEndpoint {
        @Post(consumes = MediaType.ALL, produces = MediaType.ALL)
        HttpResponse<String> status() {
            return HttpResponse.ok('{"status":"UP"}').contentType(MediaType.APPLICATION_JSON_TYPE)
        }

        @Post(value = "/truncated", consumes = MediaType.ALL, produces = MediaType.ALL)
        HttpResponse<String> truncated() {
            return HttpResponse.ok('event: next\ndata: {"data":{"ticks":1}}\n\n').contentType(MediaType.TEXT_EVENT_STREAM_TYPE)
        }

        @Post(value = "/stream", consumes = MediaType.ALL, produces = MediaType.ALL)
        HttpResponse<String> stream() {
            return HttpResponse.ok('event: next\ndata: {"status":"UP"}\n\nevent: complete\ndata:\n\n')
                    .contentType(MediaType.TEXT_EVENT_STREAM_TYPE)
        }
    }

    @ServerFilter("/graphql")
    @Requires(property = "spec.name", value = "GraphQLTesterSpec")
    static class RequestCounter {
        final AtomicInteger count = new AtomicInteger()
        final Map<String, String> lastHeaders = new java.util.concurrent.ConcurrentHashMap<>()
        final Map<String, List<String>> allHeaders = new java.util.concurrent.ConcurrentHashMap<>()

        @RequestFilter
        void count(io.micronaut.http.HttpRequest<?> request) {
            count.incrementAndGet()
            request.headers.forEach { name, values ->
                allHeaders.put(name, values.toList())
                if (!values.isEmpty()) {
                    lastHeaders.put(name, values.get(0))
                }
            }
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "GraphQLTesterSpec")
    static class TenantInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            String tenant = request.httpRequest?.headers?.get("X-Tenant") ?: "none"
            request.configureExecutionInput { it.graphQLContext([tenant: tenant]) }
            return chain.proceed(request)
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "GraphQLTesterSpec")
    static class Outcomes implements GraphQLRequestObserver {
        final Map<String, GraphQLRequestOutcome> byDocument = new java.util.concurrent.ConcurrentHashMap<>()

        @Override
        GraphQLRequestObserver.Observation observe(GraphQLRequest request) {
            return { outcome, result, error -> byDocument.put(request.document, outcome) } as GraphQLRequestObserver.Observation
        }
    }

    @Factory
    @Requires(property = "spec.name", value = "GraphQLTesterSpec")
    static class SchemaFactory {

        @Bean
        GraphQL graphQL() {
            def registry = new SchemaParser().parse('''
                type Query { books(minPages: Int): [Book!]!, partial: String, slow: String, blocking: String, interruptible: String, contextual: String, hanging: String, tenant: String, header(name: String!): String, user: String, current: String }
                type Book { title: String!, pages: Int! }
                type Subscription { ticks: Int, tenant: String, user: String }
                ''')
            def books = [[title: "Excession", pages: 451], [title: "The Dispossessed", pages: 387]]
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query")
                            .dataFetcher("books", { env ->
                                Integer min = env.getArgument("minPages")
                                min == null ? books : books.findAll { it.pages >= min }
                            } as DataFetcher)
                            .dataFetcher("partial", { env ->
                                DataFetcherResult.newResult()
                                        .error(GraphqlErrorBuilder.newError(env).message("partial failed").build())
                                        .build()
                            } as DataFetcher)
                            .dataFetcher("interruptible", { env ->
                                FETCHING.get().countDown()
                                try {
                                    new CountDownLatch(1).await(10, TimeUnit.SECONDS)
                                } catch (InterruptedException e) {
                                    INTERRUPTED.get().countDown()
                                    throw e
                                }
                                "late"
                            } as DataFetcher)
                            .dataFetcher("contextual", { env ->
                                PropagatedContext.getOrEmpty().find(Marker).map { it.value() }.orElse("none")
                            } as DataFetcher)
                            .dataFetcher("tenant", { env -> env.graphQlContext.get("tenant") } as DataFetcher)
                            .dataFetcher("header", { env ->
                                HttpRequest<?> request = env.graphQlContext.get(HttpRequest)
                                request?.headers?.get(env.getArgument("name") as String)
                            } as DataFetcher)
                            .dataFetcher("user", { env ->
                                HttpRequest<?> request = env.graphQlContext.get(HttpRequest)
                                request?.userPrincipal?.map { it.name }?.orElse(null)
                            } as DataFetcher)
                            .dataFetcher("current", { env ->
                                ServerRequestContext.currentRequest().flatMap { it.userPrincipal }.map { it.name }.orElse(null)
                            } as DataFetcher)
                            .dataFetcher("hanging", { env -> new CompletableFuture<String>() } as DataFetcher)
                            .dataFetcher("blocking", { env ->
                                Thread.sleep(500)
                                "done"
                            } as DataFetcher)
                            .dataFetcher("slow", { env ->
                                java.util.concurrent.CompletableFuture.supplyAsync({ "late" },
                                        java.util.concurrent.CompletableFuture.delayedExecutor(2, java.util.concurrent.TimeUnit.SECONDS))
                            } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Subscription")
                            .dataFetcher("ticks", { Flux.just(1, 2, 3) } as DataFetcher)
                            .dataFetcher("tenant", { env -> Flux.just(env.graphQlContext.get("tenant")) } as DataFetcher)
                            .dataFetcher("user", { env ->
                                HttpRequest<?> request = env.graphQlContext.get(HttpRequest)
                                Flux.just(request?.userPrincipal?.map { it.name }?.orElse("anonymous") ?: "anonymous")
                            } as DataFetcher))
                    .build()
            GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }
}
