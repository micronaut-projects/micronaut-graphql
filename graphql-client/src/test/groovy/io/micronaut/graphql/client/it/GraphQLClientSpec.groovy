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
package io.micronaut.graphql.client.it

import io.micronaut.context.ApplicationContext
import io.micronaut.core.type.Argument
import io.micronaut.core.order.Ordered
import io.micronaut.graphql.InputValue
import io.micronaut.graphql.client.GraphQLClientException
import io.micronaut.graphql.client.GraphQLClientHeaderProvider
import io.micronaut.graphql.client.GraphQLResponse
import io.micronaut.graphql.client.transport.GraphQLClientRequest
import io.micronaut.graphql.client.transport.HttpGraphQLClientTransport
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.body.CloseableByteBody
import io.micronaut.http.client.BlockingHttpClient
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.RawHttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.client.exceptions.ReadTimeoutException
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.json.JsonMapper
import io.micronaut.runtime.server.EmbeddedServer
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import org.reactivestreams.Publisher
import org.reactivestreams.Subscription
import reactor.core.publisher.BaseSubscriber
import reactor.core.publisher.SignalType
import spock.util.concurrent.PollingConditions

import java.time.Duration
import java.util.OptionalInt
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

class GraphQLClientSpec extends Specification {

    @Shared
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer)

    @Shared
    LibraryClient client = server.applicationContext.getBean(LibraryClient)

    @Shared
    SseLibraryClient sseClient = server.applicationContext.getBean(SseLibraryClient)

    void "a query returns the value of its root field"() {
        expect:
        client.books()[0..1] == [new BookTitle("1", "Excession"), new BookTitle("2", "SPQR")]
    }

    void "variables are bound from the parameters"() {
        expect:
        client.book("2") == new Book("2", "SPQR", 608, Genre.HISTORY, new Author("Mary Beard"))
        client.book("42") == null
    }

    void "a document file with several operations and fragments runs the named operation"() {
        expect:
        client.bookById("1").get().title() == "Excession"
        !client.bookById("42").isPresent()
        client.titles().take(2).collectList().block() == [new BookTitle("1", "Excession"), new BookTitle("2", "SPQR")]
    }

    void "a path selects a nested value"() {
        expect:
        client.author("1") == new Author("Iain M. Banks")
        client.author("42") == null
    }

    void "an empty OptionalInt leaves out a variable with a default value, and a present one is its value"() {
        given:
        CannedClient client = server.applicationContext.getBean(CannedClient)

        when:
        Map<String, Object> empty = client.variables("variables", OptionalInt.empty())
        Map<String, Object> present = client.variables("variables", OptionalInt.of(3))

        then:
        empty == [kind: "variables"]
        present == [kind: "variables", count: 3]
        present.count instanceof Number
    }

    void "optional elements of a list, an input object and a map are written as their value or null"() {
        when:
        Map<String, Object> variables = server.applicationContext.getBean(CannedClient).optionals("variables",
            [OptionalInt.of(1), OptionalInt.empty()], [Optional.of("t"), Optional.empty()],
            new CannedClient.Counts(OptionalInt.empty(), Optional.of("t")), [a: OptionalInt.of(2), b: OptionalInt.empty()])

        then: "numbers are written as numbers, and an empty value as null, not as strings"
        variables == [kind: "variables", counts: [1, null], titles: ["t", null], input: [count: null, title: "t"], map: [a: 2, b: null]]
        variables.input.containsKey("count")
        variables.counts[0] instanceof Number
        variables.map.a instanceof Number
        variables.counts.size() == 2 && variables.counts[1] == null
        variables.map.containsKey("b") && variables.map.b == null
    }

    void "the properties of an input object keep their nulls, empty strings and empty lists, sent with #method"() {
        given:
        CannedClient canned = server.applicationContext.getBean(CannedClient)

        when:
        Map<String, Object> variables = send(canned)

        then: "an input meant to clear a list, a string and a field sends them"
        variables == [kind: "variables", input: [note: "", tags: [], subtitle: null], tags: []]
        variables.input.containsKey("subtitle")

        where:
        method | send
        "POST" | { CannedClient c -> c.clearing("variables", new CannedClient.Clearing("", [], null), []) }
        "GET"  | { CannedClient c -> c.clearingViaGet("variables", new CannedClient.Clearing("", [], null), []) }
    }

    void "the properties of an input object that declare to leave out a null are left out"() {
        when:
        Map<String, Object> variables = server.applicationContext.getBean(CannedClient).omittedNulls("variables",
            new CannedClient.BookBy("1", null), new CannedClient.Page(null, null))

        then:
        variables == [kind: "variables", by: [id: "1"], page: [after: null]]
    }

    void "an omitted input value is left out of the variables, and an explicit null is sent, with #method"() {
        given:
        CannedClient canned = server.applicationContext.getBean(CannedClient)

        when: "every variable is omitted"
        Map<String, Object> variables = send(canned, InputValue.omitted(), InputValue.omitted(), InputValue.omitted())

        then:
        variables == [kind: "variables"]

        when: "every variable is null"
        variables = send(canned, InputValue.nullValue(), InputValue.nullValue(), InputValue.nullValue())

        then: "the null replaces the default value of the count"
        variables.keySet() == ["kind", "title", "count", "input"] as Set
        variables == [kind: "variables", title: null, count: null, input: null]

        when: "every variable has a value"
        variables = send(canned, InputValue.of("Matter"), InputValue.of(3), InputValue.of(
            new CannedClient.BookPatch(InputValue.of("Matter"), InputValue.omitted(), InputValue.nullValue(), [], null)))

        then:
        variables == [kind: "variables", title: "Matter", count: 3, input: [title: "Matter", author: null, chapters: [], note: null]]
        variables.input.keySet() == ["title", "author", "chapters", "note"] as Set

        where:
        method | send
        "POST" | { CannedClient c, title, count, input -> c.inputValues("variables", title, count, input) }
        "GET"  | { CannedClient c, title, count, input -> c.inputValuesViaGet("variables", title, count, input) }
    }

    void "an omitted input value of an input object is left out, at any depth"() {
        given:
        CannedClient canned = server.applicationContext.getBean(CannedClient)
        def omitted = new CannedClient.AuthorPatch(InputValue.omitted(), InputValue.omitted())

        expect: "with nothing to write, the object is empty"
        canned.patch("variables", new CannedClient.BookPatch(InputValue.omitted(), InputValue.omitted(), InputValue.of(omitted), [omitted], "")) ==
            [kind: "variables", input: [author: [:], chapters: [[:]], note: ""]]

        and: "what follows an omitted value is written"
        canned.patch("variables", new CannedClient.BookPatch(InputValue.omitted(), InputValue.of(["sf", null]),
            InputValue.of(new CannedClient.AuthorPatch(InputValue.omitted(), InputValue.of(1954))),
            [new CannedClient.AuthorPatch(InputValue.of(""), InputValue.omitted()), omitted], null)) ==
            [kind: "variables", input: [tags: ["sf", null], author: [born: 1954], chapters: [[name: ""], [:]], note: null]]

        and: "an empty list is a value"
        canned.patch("variables", new CannedClient.BookPatch(InputValue.omitted(), InputValue.of([]), InputValue.omitted(), [], "n")) ==
            [kind: "variables", input: [tags: [], chapters: [], note: "n"]]
    }

    void "a null argument leaves out a variable with a default value"() {
        expect: "the default genre, FICTION, applies"
        client.search(null, null)*.title() == ["Excession"]
        client.search(null, Genre.HISTORY)*.title() == ["SPQR"]
        client.search("Exc", Genre.HISTORY).isEmpty()
    }

    void "a subscription over a WebSocket leaves out the input values that are omitted"() {
        given:
        def input = new CannedClient.BookPatch(InputValue.omitted(), InputValue.nullValue(), InputValue.omitted(), [], null)

        expect:
        server.applicationContext.getBean(CannedClient.WebSocket).patches("variables", InputValue.omitted(), input)
            .blockFirst(Duration.ofSeconds(10)) == [kind: "variables", input: [tags: null, chapters: [], note: null]]
    }

    void "a mutation sends an input object"() {
        when:
        BookTitle added = client.addBook(new BookInput("The Hydrogen Sonata", 517, Genre.FICTION))

        then:
        added.title() == "The Hydrogen Sonata"
        client.bookById(added.id()).get().author().name() == "Anonymous"
    }

    void "the errors of a response fail a method that returns the data"() {
        when:
        client.fail()

        then:
        GraphQLClientException e = thrown()
        e.errors.size() == 1
        e.errors[0].pathString() == "fail"
        e.errors[0].message() == "Internal server error"
        e.data == [fail: null]
        e.message.startsWith("The GraphQL operation of LibraryClient.fail failed: ")
    }

    void "a method that returns the response gives the partial data and the errors"() {
        when:
        GraphQLResponse<Map<String, Object>> response = client.partial()

        then:
        response.hasErrors()
        response.errors()[0].path() == ["fail"]
        response.errors()[0].locations()[0].line() == 1
        response.data().fail == null
        response.data().books[0] == [title: "Excession"]
    }

    void "a response that is not a GraphQL response fails with the HTTP response"() {
        when:
        server.applicationContext.getBean(MissingClient).books()

        then:
        HttpClientResponseException e = thrown()
        e.status.code == 404
        e.message == "The response is not a GraphQL response: 404 Not Found"
    }

    void "asynchronous and reactive methods"() {
        expect:
        client.booksAsync().get()[0].title() == "Excession"
        client.booksMono().block()[1].title() == "SPQR"
        Flux.from(client.booksPublisher()).take(2).collectList().block()*.title() == ["Excession", "SPQR"]
    }

    void "a method that returns nothing runs the operation"() {
        when:
        client.touch()

        then:
        noExceptionThrown()
    }

    void "a subscription over a WebSocket gives the value of each event, and the connection params"() {
        given:
        def recorder = server.applicationContext.getBean(ConnectionRecorder)
        recorder.payloads.clear()

        expect:
        client.ticks(3).collectList().block(Duration.ofSeconds(10)) == [1, 2, 3]
        recorder.payloads == [[token: "secret-/"]]
        Flux.from(client.tickResponses(2)).map { it.data() }.collectList().block(Duration.ofSeconds(10)) == [1, 2]
    }

    void "a subscription over a WebSocket is cancelled"() {
        given:
        def recorder = server.applicationContext.getBean(SubscriptionRecorder)
        recorder.signals.clear()

        expect:
        client.ticks(1000).take(2).collectList().block(Duration.ofSeconds(10)) == [1, 2]
        new PollingConditions(timeout: 10).eventually {
            assert recorder.signals == [SignalType.CANCEL]
        }
    }

    void "a subscriber that falls behind a subscription over a WebSocket fails it, past the events it buffers"() {
        given:
        def values = new CopyOnWriteArrayList<Integer>()
        def failure = new CompletableFuture<Throwable>()
        def subscriber = new BaseSubscriber<Integer>() {
            @Override
            protected void hookOnSubscribe(Subscription subscription) {
                request(1)
            }

            @Override
            protected void hookOnNext(Integer value) {
                values << value
            }

            @Override
            protected void hookOnError(Throwable throwable) {
                failure.complete(throwable)
            }

            @Override
            protected void hookOnComplete() {
                failure.complete(null)
            }
        }

        def recorder = server.applicationContext.getBean(SubscriptionRecorder)
        recorder.signals.clear()

        when: "the subscriber requests one event, and the service sends more than it buffers"
        server.applicationContext.getBean(SchemalessClient).burst(1000).subscribe(subscriber)

        then: "the overflow closes the connection, which cancels the service's subscription"
        new PollingConditions(timeout: 10).eventually {
            assert recorder.signals == [SignalType.CANCEL]
        }
        values == [1]

        when: "the subscriber requests the rest"
        subscriber.request(Long.MAX_VALUE)
        Throwable error = failure.get(10, TimeUnit.SECONDS)

        then: "it gets the events that were buffered, and then the failure"
        values == (1..33).toList()
        error instanceof IllegalStateException
        error.message == "The subscriber of the GraphQL subscription fell more than 32 events behind the service, the maximum that" +
            " graphql.client.max-buffered-events sets"
    }

    void "the error of a subscription over a WebSocket fails it"() {
        when:
        def values = []
        client.failing().doOnNext { values << it }.blockLast(Duration.ofSeconds(10))

        then:
        GraphQLClientException e = thrown()
        values == [1]
        e.errors.size() == 1
    }

    void "a subscription over server-sent events"() {
        expect:
        sseClient.ticks(3).collectList().block(Duration.ofSeconds(10)) == [1, 2, 3]
    }

    void "the error of a subscription over server-sent events fails it"() {
        when:
        def values = []
        sseClient.failing().doOnNext { values << it }.blockLast(Duration.ofSeconds(10))

        then:
        GraphQLClientException e = thrown()
        values == [1]
    }

    void "the names that the naming strategy of a class makes are those that its schema was checked for"() {
        given:
        NamingClient.Person person = new NamingClient.Person("Ann", "A")

        expect: "the service was sent them"
        JsonMapper jsonMapper = server.applicationContext.getBean(JsonMapper)
        jsonMapper.readValue(jsonMapper.writeValueAsString(person), Map) == [first_name: "Ann", nick: "A"]

        and: "the client reads them"
        server.applicationContext.getBean(NamingClient).echo("variables", person).person() == person
    }

    void "without a schema, a publisher gives the elements of a list, or a single value"() {
        given:
        def schemaless = server.applicationContext.getBean(SchemalessClient)

        expect:
        schemaless.title("1").collectList().block(Duration.ofSeconds(10)) == ["Excession"]
        schemaless.books().take(2).collectList().block(Duration.ofSeconds(10)) == [new BookTitle("1", "Excession"), new BookTitle("2", "SPQR")]
        schemaless.title("42").collectList().block(Duration.ofSeconds(10)) == []
    }

    void "the extensions of a response keep their null values"() {
        when:
        GraphQLResponse<String> response = server.applicationContext.getBean(CannedClient).response("extensions")

        then:
        response.data() == "v"
        response.extensions().containsKey("trace")
        response.extensions().trace == null
    }

    void "a response that is not a GraphQL response fails, and a null value of the data does not"() {
        given:
        def canned = server.applicationContext.getBean(CannedClient)

        expect:
        canned.value("null-value") == null

        when:
        canned.value("empty")

        then:
        HttpClientResponseException e = thrown()
        e.message == "The response is not a GraphQL response: 200 OK"

        when:
        server.applicationContext.getBean(CannedClient.Sse).values("empty-event").collectList().block(Duration.ofSeconds(10))

        then:
        IllegalStateException e2 = thrown()
        e2.message == "An event of the GraphQL subscription is not a GraphQL response: it needs data, an object or null, or errors," +
            " a non-empty list of errors with messages"
    }

    @Unroll
    void "an event over server-sent events whose payload is not a GraphQL response fails the subscription: #kind"() {
        when:
        server.applicationContext.getBean(CannedClient.Sse).values(kind).collectList().block(Duration.ofSeconds(10))

        then:
        IllegalStateException e = thrown()
        e.message == "An event of the GraphQL subscription is not a GraphQL response: it needs data, an object or null, or errors," +
            " a non-empty list of errors with messages"

        where:
        kind << ["empty-errors-event", "data-not-an-object-event"]
    }

    @Unroll
    void "a payload that cannot be read fails the response with an error that describes it: #kind"() {
        when:
        Flux<?> payloads = kind.startsWith("defer")
            ? server.applicationContext.getBean(CannedClient).deferred(kind)
            : server.applicationContext.getBean(CannedClient.Sse).values(kind)
        payloads.collectList().block(Duration.ofSeconds(10))

        then:
        IllegalStateException e = thrown()
        e.message == message
        causes(e).every { !it.message.contains("sample") }

        where:
        kind                              | message
        "event-that-is-not-json"          | "An event of the GraphQL subscription is not JSON"
        "defer-sse-not-json"              | "A payload of the incremental GraphQL response is not JSON"
        "defer-multipart-not-json"        | "A payload of the incremental GraphQL response is not JSON"
        "defer-multipart-without-headers" | "The incremental GraphQL multipart response is malformed: it ends early, or has a delimiter or a header that is not valid"
    }

    @Unroll
    void "a message over a WebSocket that is not a GraphQL response fails the subscription: #kind"() {
        when:
        server.applicationContext.getBean(CannedClient.WebSocket).values(kind).collectList().block(Duration.ofSeconds(10))

        then:
        IllegalStateException e = thrown()
        e.message == message

        where:
        kind                    | message
        "empty-error"           | "The GraphQL service sent an error message whose payload is not a GraphQL error list: it needs a non-empty list of errors with messages"
        "error-without-message" | "The GraphQL service sent an error message whose payload is not a GraphQL error list: it needs a non-empty list of errors with messages"
        "data-not-an-object"    | "The GraphQL service sent a next message whose payload is not a GraphQL response: it needs data, an object or null, or errors, a non-empty list of errors with messages"
    }

    void "an error message over a WebSocket ends the subscription with its errors"() {
        when:
        List<GraphQLResponse<String>> responses = server.applicationContext.getBean(CannedClient.WebSocket).responses("error")
            .collectList().block(Duration.ofSeconds(10))

        then:
        responses.size() == 1
        responses[0].errors()*.message() == ["Not valid"]
    }

    void "an event over server-sent events longer than the maximum fails the subscription"() {
        when:
        server.applicationContext.getBean(CannedClient.Sse).values("oversized-event").collectList().block(Duration.ofSeconds(10))

        then:
        IllegalStateException e = thrown()
        e.message == "A server-sent event of the GraphQL subscription is longer than 65536 bytes, the maximum that" +
            " graphql.client.max-event-size sets"
    }

    void "a subscription over server-sent events that ends without a complete event fails"() {
        when:
        def values = new CopyOnWriteArrayList<String>()
        server.applicationContext.getBean(CannedClient.Sse).values("truncated-events").doOnNext { values << it }
            .blockLast(Duration.ofSeconds(10))

        then:
        IllegalStateException e = thrown()
        e.message == "The event stream of the GraphQL response ended before its complete event"
        values == ["a"]
    }

    void "a subscription over server-sent events ends with a complete event that has no data"() {
        expect:
        server.applicationContext.getBean(CannedClient.Sse).values("complete-without-data").collectList().block(Duration.ofSeconds(10)) == ["a"]
    }

    void "a subscription over server-sent events outlives the read timeout of the client while it is quiet"() {
        given:
        EmbeddedServer quiet = ApplicationContext.run(EmbeddedServer, ["micronaut.http.client.read-timeout": "1s"])

        expect:
        quiet.applicationContext.getBean(CannedClient.Sse).values("quiet-events").collectList().block(Duration.ofSeconds(30)) == ["a", "b"]

        cleanup:
        quiet?.close()
    }

    void "a subscription over server-sent events that is quiet for longer than the idle timeout fails"() {
        given:
        EmbeddedServer quiet = ApplicationContext.run(EmbeddedServer, ["graphql.client.sse-idle-timeout": "500ms"])
        def values = new CopyOnWriteArrayList<String>()

        when:
        quiet.applicationContext.getBean(CannedClient.Sse).values("quiet-events").doOnNext { values << it }
            .blockLast(Duration.ofSeconds(30))

        then:
        thrown(ReadTimeoutException)
        values == ["a"]

        cleanup:
        quiet?.close()
    }

    void "cancelling a quiet subscription over server-sent events closes its connection at once"() {
        given:
        CannedApi api = server.applicationContext.getBean(CannedApi)
        int cancelled = api.cancelledStreams

        when:
        server.applicationContext.getBean(CannedClient.Sse).values("endless-events").blockFirst(Duration.ofSeconds(10))

        then: "well before the client would have stopped draining the response"
        new PollingConditions(timeout: 3).eventually { assert api.cancelledStreams == cancelled + 1 }
    }

    void "a subscription over server-sent events runs with a raw client that supports no options"() {
        given:
        HttpClient http = HttpClient.create(server.URL)
        def transport = new HttpGraphQLClientTransport(new PlainRawClient(http), "/canned", server.applicationContext.getBean(JsonMapper))

        expect:
        transport.executeSubscription(new GraphQLClientRequest("subscription { value }", null, [kind: "quiet-events"], [:]))
            .collectList().block(Duration.ofSeconds(30))*.get("data")*.get("value")*.stringValue == ["a", "b"]

        cleanup:
        http?.close()
    }

    void "a value that the return type cannot hold fails with the operation, the path and the type, but not the value"() {
        when:
        server.applicationContext.getBean(CannedClient).number("secret")

        then:
        UncheckedIOException e = thrown()
        e.message == "The value at value of the response of the GraphQL operation of CannedClient.number cannot be converted to" +
            " java.lang.Integer"
        !e.message.contains("s3cr3t-payload")
    }

    @Unroll
    void "a response whose envelope is not that of a GraphQL response fails: #kind"() {
        when:
        server.applicationContext.getBean(CannedClient).value(kind)

        then:
        HttpClientResponseException e = thrown()
        e.message == "The response is not a GraphQL response: 200 OK"

        where:
        kind << ["empty-errors", "errors-not-a-list", "error-without-message", "data-not-an-object", "empty", "has-next-only"]
    }

    void "a response with partial data and errors is a GraphQL response"() {
        when:
        GraphQLResponse<String> response = server.applicationContext.getBean(CannedClient).response("partial")

        then:
        response.data() == "v"
        response.errors()*.message() == ["m"]
    }

    @Unroll
    void "an invalid #property fails the client before it connects"() {
        given:
        EmbeddedServer invalid = ApplicationContext.run(EmbeddedServer, [("graphql.client." + property): value])

        when:
        invalid.applicationContext.getBean(LibraryClient).ticks(1).blockLast(Duration.ofSeconds(10))

        then:
        Exception e = thrown()
        causes(e).any { it instanceof IllegalArgumentException && it.message == "graphql.client." + property + " must be positive: " + message }
        invalid.applicationContext.getBean(ConnectionRecorder).payloads.isEmpty()

        cleanup:
        invalid?.close()

        where:
        property              | value | message
        "max-buffered-events" | 0     | "0"
        "max-event-size"      | -1    | "-1"
        "sse-idle-timeout"    | "0s"  | "PT0S"
    }

    void "query operations can use HTTP GET when enabled"() {
        expect:
        server.applicationContext.getBean(CannedClient).valueViaGet("method") == "GET"
    }

    void "static @Header annotations, @Header parameters, and GraphQLClientHeaderProvider send headers"() {
        given:
        EmbeddedServer headerServer = ApplicationContext.run(EmbeddedServer, [
            "spec.name": "header-test"
        ])
        headerServer.applicationContext.registerSingleton(
            io.micronaut.graphql.client.GraphQLClientHeaderProvider,
            { String id -> Mono.just(["X-Provider": "from-provider-" + (id.startsWith("/") ? "rel" : "abs"),
                                      "x-client": "from-provider", "x-param": "from-provider"]) } as io.micronaut.graphql.client.GraphQLClientHeaderProvider
        )

        when:
        Map<String, Object> echoed = headerServer.applicationContext.getBean(CannedClient).withHeaders("headers", "param-val")

        then:
        echoed == [
            "X-Client": "canned",
            "X-Method": "method-val",
            "X-Param": "param-val",
            "X-Provider": "from-provider-rel"
        ]

        cleanup:
        headerServer?.close()
    }

    void "automatic persisted queries register on PersistedQueryNotFound and reuse hash afterwards"() {
        given:
        EmbeddedServer apqServer = ApplicationContext.run(EmbeddedServer, [
            "graphql.client.automatic-persisted-queries": true
        ])
        CannedClient apqClient = apqServer.applicationContext.getBean(CannedClient)
        CannedApi api = apqServer.applicationContext.getBean(CannedApi)

        when: "first call misses server cache and automatically registers"
        String first = apqClient.value("method")

        then:
        first == "POST"
        api.apqRequests == 2

        when: "second call hits registered hash without resending document"
        String second = apqClient.valueViaGet("method")

        then: "the hash alone is sent, and found: three requests across the two calls"
        second == "GET"
        api.apqRequests == 3
        api.apqLog == ["POST hash only", "POST with document", "GET hash only"]

        cleanup:
        apqServer?.close()
    }

    void "automatic persisted queries register on the code of a missing document, whatever its message"() {
        given:
        EmbeddedServer apqServer = ApplicationContext.run(EmbeddedServer, [
            "graphql.client.automatic-persisted-queries": true
        ])
        CannedApi api = apqServer.applicationContext.getBean(CannedApi)

        when:
        String value = apqServer.applicationContext.getBean(CannedClient).value("apq-code-only")

        then:
        value == "registered"
        api.apqLog == ["POST hash only", "POST with document"]

        cleanup:
        apqServer?.close()
    }

    void "a mutation that ran, with a field error named PersistedQueryNotFound, is sent once: #description"() {
        given:
        EmbeddedServer apqServer = ApplicationContext.run(EmbeddedServer, [
            "graphql.client.automatic-persisted-queries": true
        ])
        CannedApi api = apqServer.applicationContext.getBean(CannedApi)

        when:
        GraphQLResponse<String> response = apqServer.applicationContext.getBean(CannedClient).mutate(kind)

        then: "the result is the response, and the document is not sent to register it"
        response.data() == data
        response.errors()*.message() == ["PersistedQueryNotFound"]
        api.apqLog == ["POST hash only"]

        cleanup:
        apqServer?.close()

        where:
        description                                 | kind          | data
        "with part of its data"                     | "apq-partial" | "v"
        "with a data of null, as a failed non-null field leaves" | "apq-null" | null
    }

    @Unroll
    void "a byte[] is sent as Base64, #description"() {
        given:
        EmbeddedServer binaryServer = ApplicationContext.run(EmbeddedServer, properties)
        CannedClient canned = binaryServer.applicationContext.getBean(CannedClient)
        byte[] bytes = [1, -2, 3]
        def input = new CannedClient.BinaryInput(bytes, [bytes, new byte[0]], [bytes[0]])
        def sent = [content: "Af4D", parts: ["Af4D", ""], numbers: [1]]

        expect:
        canned.binary("variables", bytes, input) == [kind: "variables", content: "Af4D", input: sent]
        canned.binaryViaGet("variables", bytes, input) == [kind: "variables", content: "Af4D", input: sent]

        and: "read as one, or as the numbers of its bytes"
        canned.content("base64") == bytes
        canned.content("byte-numbers") == bytes

        cleanup:
        binaryServer?.close()

        where:
        description                                       | properties
        "whatever the default of the application's JSON"  | [:]
        "as the application's JSON is configured to"      | ["micronaut.serde.write-binary-as-array": false]
    }

    @Unroll
    void "a service without persisted queries is sent documents alone: #transport, #description"() {
        given:
        EmbeddedServer apqServer = ApplicationContext.run(EmbeddedServer, [
            "graphql.client.automatic-persisted-queries": true
        ])
        CannedApi api = apqServer.applicationContext.getBean(CannedApi)
        CannedClient canned = apqServer.applicationContext.getBean(CannedClient)
        api.answerPersistedQueries('{"errors":[' + error + ']}')

        expect: "the document that the service did not run is sent without its hash"
        send(canned) == result
        api.apqLog == [log]

        and: "no other operation tries its hash"
        send(canned) == result
        canned.value("method") == "POST"
        api.apqLog == [log]

        cleanup:
        apqServer?.close()

        where:
        [request, refusal] << [
            [
                ["a query", "POST hash only", { CannedClient c -> c.value("method") }, "POST"],
                ["a query over GET", "GET hash only", { CannedClient c -> c.valueViaGet("method") }, "GET"],
                ["a mutation", "POST hash only", { CannedClient c -> c.mutate("method").data() }, "POST"],
                ["a deferred query", "POST hash only", { CannedClient c -> c.deferredBlocking("defer-sse").detail() }, "Deferred"]
            ],
            [
                ["by the message", '{"message":"PersistedQueryNotSupported"}'],
                ["by the code of this module's server", '{"message":"No","extensions":{"code":"PERSISTED_QUERY_NOT_SUPPORTED"}}'],
                ["by the classification as a code", '{"message":"No","extensions":{"code":"PERSISTED_DOCUMENT_NOT_SUPPORTED"}}']
            ]
        ].combinations()
        transport = request[0]
        log = request[1]
        send = request[2]
        result = request[3]
        description = refusal[0]
        error = refusal[1]
    }

    @Unroll
    void "an operation that ran, with an error named PersistedQueryNotSupported, is sent once: #description"() {
        given:
        EmbeddedServer apqServer = ApplicationContext.run(EmbeddedServer, [
            "graphql.client.automatic-persisted-queries": true
        ])
        CannedApi api = apqServer.applicationContext.getBean(CannedApi)
        CannedClient canned = apqServer.applicationContext.getBean(CannedClient)
        api.answerPersistedQueries(answer)

        when:
        GraphQLResponse<String> response = canned.mutate("method")

        then:
        response.data() == data
        response.errors()*.message() == ["PersistedQueryNotSupported"]
        api.apqLog == ["POST hash only"]

        when: "the service has not refused persisted queries"
        canned.mutate("method")

        then:
        api.apqLog == ["POST hash only", "POST hash only"]

        cleanup:
        apqServer?.close()

        where:
        description           | data | answer
        "with its data"       | "v"  | '{"data":{"value":"v"},"errors":[{"message":"PersistedQueryNotSupported"}]}'
        "with a data of null" | null | '{"data":null,"errors":[{"message":"PersistedQueryNotSupported","path":["value"]}]}'
        "with a field error"  | null | '{"errors":[{"message":"PersistedQueryNotSupported","path":["value"]}]}'
    }

    void "a service that refuses the hash of a document sent for registration too is sent the document alone"() {
        given:
        EmbeddedServer apqServer = ApplicationContext.run(EmbeddedServer, [
            "graphql.client.automatic-persisted-queries": true
        ])
        CannedApi api = apqServer.applicationContext.getBean(CannedApi)
        api.answerPersistedQueries('{"errors":[{"message":"PersistedQueryNotFound"}]}',
            '{"errors":[{"message":"PersistedQueryNotSupported"}]}')

        expect:
        apqServer.applicationContext.getBean(CannedClient).value("method") == "POST"
        api.apqLog == ["POST hash only", "POST with document"]

        cleanup:
        apqServer?.close()
    }

    @Unroll
    void "a client with automatic persisted queries runs its operations on this module's server without persisted documents, GET #useGet"() {
        given: "a server whose persisted documents are off, as they are by default"
        EmbeddedServer apqServer = ApplicationContext.run(EmbeddedServer, [
            "graphql.client.automatic-persisted-queries": true,
            "graphql.client.use-get-for-queries": useGet
        ])
        LibraryClient library = apqServer.applicationContext.getBean(LibraryClient)

        expect:
        library.books()*.title() == ["Excession", "SPQR"]
        library.addBook(new BookInput("Matter", 593, Genre.FICTION)).title() == "Matter"
        library.books()*.title() == ["Excession", "SPQR", "Matter"]

        cleanup:
        apqServer?.close()

        where:
        useGet << [false, true]
    }

    void "client @defer consumes both SSE and multipart/mixed incremental responses progressively"() {
        given:
        CannedClient canned = server.applicationContext.getBean(CannedClient)

        when:
        List<CannedClient.DeferredBook> sse = canned.deferred("defer-sse").collectList().block(Duration.ofSeconds(10))
        List<CannedClient.DeferredBook> multipart = canned.deferred("defer-multipart").collectList().block(Duration.ofSeconds(10))

        then:
        sse == [
            new CannedClient.DeferredBook("1", "Initial", null),
            new CannedClient.DeferredBook("1", "Initial", "Deferred")
        ]
        multipart == [
            new CannedClient.DeferredBook("1", "Initial", null),
            new CannedClient.DeferredBook("1", "Initial", "Multipart")
        ]
    }

    void "a method that returns one value gives it once every deferred field has arrived: #method"() {
        given:
        CannedClient canned = server.applicationContext.getBean(CannedClient)

        when:
        def sse = result(canned."$method"("defer-sse"))
        def multipart = result(canned."$method"("defer-multipart"))

        then:
        sse == new CannedClient.DeferredBook("1", "Initial", "Deferred")
        multipart == new CannedClient.DeferredBook("1", "Initial", "Multipart")

        when: "the error of a deferred field arrives after the first snapshot"
        result(canned."$method"("defer-sse-error"))

        then:
        GraphQLClientException e = thrown()
        e.errors*.message == ["late"]

        where:
        method << ["deferredBlocking", "deferredStage", "deferredMono"]
    }

    void "an incremental response over server-sent events ends with its complete event, or its last payload"() {
        given:
        CannedClient canned = server.applicationContext.getBean(CannedClient)

        expect:
        canned.deferredBlocking("defer-sse-without-complete") == new CannedClient.DeferredBook("1", "Initial", "Deferred")
        canned.deferredBlocking("defer-sse-complete-without-data") == new CannedClient.DeferredBook("1", "Initial", "Whole")

        when: "the stream ends though its last payload announced another"
        canned.deferredBlocking("defer-sse-truncated")

        then:
        IllegalStateException e = thrown()
        e.message == "The event stream of the GraphQL response ended before its complete event"
    }

    private static Object result(Object value) {
        if (value instanceof java.util.concurrent.CompletionStage) {
            try {
                return value.toCompletableFuture().get(10, java.util.concurrent.TimeUnit.SECONDS)
            } catch (java.util.concurrent.ExecutionException e) {
                throw e.cause
            }
        }
        value instanceof Mono ? value.block(Duration.ofSeconds(10)) : value
    }

    void "each element of a list delivered incrementally is given once"() {
        given:
        CannedClient canned = server.applicationContext.getBean(CannedClient)

        expect: "a streamed item as it arrives, even one equal to an earlier item"
        canned.streamedTitles("stream-sse").collectList().block(Duration.ofSeconds(10)) == ["A", "B", "C", "A"]

        and: "an item with deferred fields once they have arrived"
        canned.deferredBooks("defer-list-sse").collectList().block(Duration.ofSeconds(10)) == [
            new CannedClient.DeferredBook("1", "A", "a"),
            new CannedClient.DeferredBook("2", "B", "b")
        ]
    }

    void "a multipart/mixed response that ends within a part fails, rather than dropping the part"() {
        given:
        CannedClient canned = server.applicationContext.getBean(CannedClient)

        when:
        List<reactor.core.publisher.Signal<CannedClient.DeferredBook>> signals = canned.deferred("defer-multipart-truncated")
            .materialize()
            .collectList()
            .block(Duration.ofSeconds(10))

        then:
        signals.size() == 2
        signals[0].get() == new CannedClient.DeferredBook("1", "Initial", null)
        signals[1].isOnError()
        signals[1].throwable instanceof IllegalStateException
        signals[1].throwable.message == "The incremental GraphQL multipart response is malformed: it ends early," +
            " or has a delimiter or a header that is not valid"
    }

    void "an incremental response that ends properly although its last payload announced another fails: #kind"() {
        given:
        CannedClient canned = server.applicationContext.getBean(CannedClient)
        String message = "The incremental GraphQL response ended before its last payload, the one with a hasNext of false"

        when: "the method gives the snapshots, the first of which arrived"
        List<reactor.core.publisher.Signal<CannedClient.DeferredBook>> signals = canned.deferred(kind)
            .materialize()
            .collectList()
            .block(Duration.ofSeconds(10))

        then:
        signals.size() == snapshots + 1
        signals.take(snapshots).every { it.get() == new CannedClient.DeferredBook("1", "Initial", null) }
        signals.last().throwable instanceof IllegalStateException
        signals.last().throwable.message == message

        when: "the method returns one value, which lacks what is missing"
        canned.deferredBlocking(kind)

        then:
        IllegalStateException e = thrown()
        e.message == message

        where:
        kind                          || snapshots
        "defer-multipart-incomplete"  || 1
        "defer-multipart-unannounced" || 2
        "defer-multipart-empty"       || 0
        "defer-sse-incomplete"        || 1
        "defer-sse-incomplete-without-data" || 1
        "defer-sse-unannounced"       || 2
        "defer-sse-empty"             || 0
    }

    void "a response to an operation with @defer that is not delivered incrementally needs no hasNext"() {
        expect:
        server.applicationContext.getBean(CannedClient).deferredBlocking("defer-multipart-whole") ==
            new CannedClient.DeferredBook("1", "Initial", "Whole")
    }

    void "a deferred fragment that takes longer than the read timeout of the client fails with that timeout, after the first result: #kind"() {
        given:
        EmbeddedServer impatient = ApplicationContext.run(EmbeddedServer, ["micronaut.http.client.read-timeout": "1s"])
        CannedClient canned = impatient.applicationContext.getBean(CannedClient)

        when:
        List<reactor.core.publisher.Signal<CannedClient.DeferredBook>> signals = canned.deferred(kind)
            .materialize()
            .collectList()
            .block(Duration.ofSeconds(30))

        then:
        signals.size() == 2
        signals[0].get() == new CannedClient.DeferredBook("1", "Initial", null)
        signals[1].throwable instanceof ReadTimeoutException

        when: "the method returns one value, which needs every fragment"
        canned.deferredBlocking(kind)

        then:
        thrown(ReadTimeoutException)

        cleanup:
        impatient?.close()

        where:
        kind << ["defer-multipart-quiet", "defer-sse-quiet"]
    }

    void "client @defer reads multipart/mixed parts whose boundaries, line breaks and characters are split between chunks"() {
        when:
        List<CannedClient.DeferredBook> books = server.applicationContext.getBean(CannedClient)
            .deferred("defer-multipart-split").collectList().block(Duration.ofSeconds(10))

        then:
        books == [
            new CannedClient.DeferredBook("1", "Initial", null),
            new CannedClient.DeferredBook("1", "Initial", "M\u00e9lange")
        ]
    }

    void "a part of a multipart/mixed response longer than the maximum fails the operation"() {
        when:
        server.applicationContext.getBean(CannedClient).deferred("defer-multipart-oversized").collectList().block(Duration.ofSeconds(10))

        then:
        IllegalStateException e = thrown()
        e.message == "An incremental GraphQL multipart part exceeds 65536 bytes, the maximum that graphql.client.max-event-size sets"
    }

    void "synchronous client call fails fast on non-blocking event-loop threads"() {
        given:
        CannedClient canned = server.applicationContext.getBean(CannedClient)

        when:
        Mono.fromCallable { canned.value("method") }
            .subscribeOn(reactor.core.scheduler.Schedulers.parallel())
            .block(Duration.ofSeconds(5))

        then:
        IllegalStateException e = thrown()
        e.message.contains("non-blocking event-loop thread")
    }

    void "WebSocket client multiplexes concurrent subscriptions on one connection"() {
        given:
        EmbeddedServer wsServer = ApplicationContext.run(EmbeddedServer)
        CannedWebSocket ws = wsServer.applicationContext.getBean(CannedWebSocket)
        CannedClient.WebSocket wsClient = wsServer.applicationContext.getBean(CannedClient.WebSocket)
        ws.resetTracking(0)

        when:
        List<String> firstEvents = new CopyOnWriteArrayList<>()
        List<String> secondEvents = new CopyOnWriteArrayList<>()
        def s1 = wsClient.values("multiplex-a").doOnNext { firstEvents << it }.subscribe()
        def s2 = wsClient.values("multiplex-b").doOnNext { secondEvents << it }.subscribe()

        new PollingConditions(timeout: 5).eventually {
            assert !firstEvents.isEmpty()
            assert !secondEvents.isEmpty()
        }

        then:
        ws.connections == 1
        ws.seenOperationIds.size() == 2
        firstEvents[0].startsWith("a-")
        secondEvents[0].startsWith("b-")

        cleanup:
        s1?.dispose()
        s2?.dispose()
        wsServer?.close()
    }

    void "a WebSocket reconnection resolves the headers of the header providers again"() {
        given: "a header provider whose token is refreshed each time it is asked"
        EmbeddedServer wsServer = ApplicationContext.run(EmbeddedServer, [
            "graphql.client.web-socket-reconnect-attempts": 1,
            "graphql.client.web-socket-reconnect-delay": "50ms"
        ])
        def tokens = new java.util.concurrent.atomic.AtomicInteger()
        wsServer.applicationContext.registerSingleton(io.micronaut.graphql.client.GraphQLClientHeaderProvider,
            { String id -> Mono.fromCallable { [Authorization: "Bearer " + tokens.incrementAndGet()] } }
                as io.micronaut.graphql.client.GraphQLClientHeaderProvider)
        CannedWebSocket ws = wsServer.applicationContext.getBean(CannedWebSocket)
        CannedClient.WebSocket wsClient = wsServer.applicationContext.getBean(CannedClient.WebSocket)
        ws.resetTracking(1)

        when: "the service drops the connection, and the client reconnects"
        List<String> events = wsClient.values("reconnect").collectList().block(Duration.ofSeconds(10))

        then: "the new connection has the refreshed token"
        events == ["recovered"]
        ws.authorizations == ["Bearer 1", "Bearer 2"]

        cleanup:
        wsServer?.close()
    }

    void "WebSocket client sends keep-alive pings and reconnects after unexpected close"() {
        given:
        EmbeddedServer wsServer = ApplicationContext.run(EmbeddedServer, [
            "graphql.client.web-socket-keep-alive": "150ms",
            "graphql.client.web-socket-reconnect-attempts": 2,
            "graphql.client.web-socket-reconnect-delay": "50ms"
        ])
        CannedWebSocket ws = wsServer.applicationContext.getBean(CannedWebSocket)
        CannedClient.WebSocket wsClient = wsServer.applicationContext.getBean(CannedClient.WebSocket)
        ws.resetTracking(1)

        when:
        List<String> events = wsClient.values("reconnect").collectList().block(Duration.ofSeconds(10))

        then:
        events == ["recovered"]
        ws.connections == 2

        when: "idle multiplexed subscription waits past keep-alive interval"
        ws.resetTracking(0)
        def s = wsClient.values("multiplex-a").subscribe()
        new PollingConditions(timeout: 5).eventually {
            assert ws.pingsReceived >= 1
        }

        then:
        ws.pingsReceived >= 1

        cleanup:
        s?.dispose()
        wsServer?.close()
    }

    @Unroll
    void "answering the pings of the service keeps a quiet subscription open: keep-alive #keepAlive of the service"() {
        given: "a server that closes a connection from which it reads nothing for a second"
        EmbeddedServer wsServer = ApplicationContext.run(EmbeddedServer, [
            "graphql.graphql-ws.keep-alive": keepAlive,
            "micronaut.server.read-idle-timeout": "1s"
        ])
        SchemalessClient wsClient = wsServer.applicationContext.getBean(SchemalessClient)
        def events = new java.util.concurrent.CopyOnWriteArrayList<Integer>()
        def ended = new java.util.concurrent.CountDownLatch(1)

        when: "the only event of the subscription arrives, and nothing after it"
        def subscription = wsClient.burst(1).subscribe({ events << it }, { ended.countDown() })
        boolean closed = ended.await(3, java.util.concurrent.TimeUnit.SECONDS)

        then:
        events == [1]
        closed == !open

        cleanup:
        subscription?.dispose()
        wsServer?.close()

        where:
        keepAlive | open
        "200ms"   | true
        "0s"      | false
    }

    @Unroll
    void "a call fails when the type of its value throws an error as it is read: #description"() {
        given:
        def context = server.applicationContext

        when:
        async { call(context) }.get(5, TimeUnit.SECONDS)

        then:
        ExecutionException e = thrown()
        causes(e).any { it instanceof NoClassDefFoundError }

        where:
        description                             | call
        "a value"                               | { it.getBean(FailingClient).blocking("secret") }
        "a stage"                               | { it.getBean(FailingClient).stage("secret").toCompletableFuture().get(4, TimeUnit.SECONDS) }
        "a Mono"                                | { it.getBean(FailingClient).mono("secret").block(Duration.ofSeconds(4)) }
        "a Flux"                                | { it.getBean(FailingClient).flux("secret").blockLast(Duration.ofSeconds(4)) }
        "a value deferred in server-sent events" | { it.getBean(FailingClient).deferred("defer-sse").blockLast(Duration.ofSeconds(4)) }
        "a value deferred in multipart/mixed"   | { it.getBean(FailingClient).deferred("defer-multipart").blockLast(Duration.ofSeconds(4)) }
        "an event over a WebSocket"             | { it.getBean(FailingClient).events("multiplex-a").blockLast(Duration.ofSeconds(4)) }
        "a server-sent event"                   | { it.getBean(FailingClient.Sse).events("endless-events").blockLast(Duration.ofSeconds(4)) }
    }

    @Unroll
    void "a call whose headers are given later fails when a variable throws an error as it is written: #description"() {
        given:
        EmbeddedServer later = serverWithHeaders { Mono.delay(Duration.ofMillis(10)).thenReturn([:]) }

        when:
        async { call(later.applicationContext) }.get(5, TimeUnit.SECONDS)

        then:
        ExecutionException e = thrown()
        causes(e).any { it instanceof NoClassDefFoundError }

        cleanup:
        later?.close()

        where:
        description          | call
        "POST"               | { it.getBean(FailingClient).post("secret", new FailingClient.Unwritable()).block(Duration.ofSeconds(4)) }
        "GET"                | { it.getBean(FailingClient).get("secret", new FailingClient.Unwritable()).block(Duration.ofSeconds(4)) }
        "deferred fragments" | { it.getBean(FailingClient).defer("defer-sse", new FailingClient.Unwritable()).blockLast(Duration.ofSeconds(4)) }
        "server-sent events" | { it.getBean(FailingClient.Sse).subscribe("endless-events", new FailingClient.Unwritable()).blockLast(Duration.ofSeconds(4)) }
    }

    @Unroll
    void "a call fails when a header provider that is asked after another #description"() {
        given:
        EmbeddedServer failing = serverWithHeaders({ Mono.delay(Duration.ofMillis(10)).thenReturn([:]) }, headers)

        when:
        async { call(failing.applicationContext) }.get(5, TimeUnit.SECONDS)

        then:
        ExecutionException e = thrown()
        causes(e).any { it instanceof NoClassDefFoundError }

        cleanup:
        failing?.close()

        where:
        [[description, headers], call] << [
                [["throws an error", { throw new NoClassDefFoundError("example/Missing") }],
                 ["signals an error", { Mono.error(new NoClassDefFoundError("example/Missing")) }]],
                [{ it.getBean(CannedClient).value("method") },
                 { it.getBean(CannedClient.WebSocket).values("multiplex-a").blockLast(Duration.ofSeconds(4)) }]
        ].combinations()
    }

    @Unroll
    void "a call fails when a filter of the HTTP client throws an error on its #filtered: #description"() {
        given:
        EmbeddedServer failing = serverWithHeaders("spec.failing-filter": filtered, { Mono.delay(Duration.ofMillis(10)).thenReturn([:]) })

        when:
        async { call(failing.applicationContext) }.get(5, TimeUnit.SECONDS)

        then:
        ExecutionException e = thrown()
        causes(e).any { it instanceof NoClassDefFoundError }

        cleanup:
        failing?.close()

        where:
        [filtered, [description, call]] << [
                ["request", "response"],
                [["a value", { it.getBean(CannedClient).value("method") }],
                 ["deferred fragments", { it.getBean(CannedClient).deferred("defer-sse").blockLast(Duration.ofSeconds(4)) }],
                 ["server-sent events", { it.getBean(CannedClient.Sse).values("endless-events").blockLast(Duration.ofSeconds(4)) }]]
        ].combinations()
    }

    private static EmbeddedServer serverWithHeaders(Map<String, Object> properties = [:], Closure<Publisher<Map<String, String>>>... providers) {
        EmbeddedServer headerServer = ApplicationContext.run(EmbeddedServer, properties)
        providers.eachWithIndex { provider, index ->
            headerServer.applicationContext.registerSingleton(GraphQLClientHeaderProvider,
                new OrderedHeaderProvider(provider, index), Qualifiers.byName("provider" + index))
        }
        headerServer
    }

    static class OrderedHeaderProvider implements GraphQLClientHeaderProvider, Ordered {

        final Closure<Publisher<Map<String, String>>> provider
        final int order

        OrderedHeaderProvider(Closure<Publisher<Map<String, String>>> provider, int order) {
            this.provider = provider
            this.order = order
        }

        @Override
        Publisher<Map<String, String>> headers(String clientId) {
            provider.call()
        }
    }

    /**
     * Runs a call on a thread of its own, which a call that never ends holds.
     */
    private static CompletableFuture<Object> async(Closure<Object> call) {
        CompletableFuture.supplyAsync({ call() }, { Thread.startVirtualThread(it) } as Executor)
    }

    /**
     * A raw client of before the options of an exchange, which it does not support.
     */
    static class PlainRawClient implements HttpClient, RawHttpClient {

        final HttpClient client

        PlainRawClient(HttpClient client) {
            this.client = client
        }

        @Override
        Publisher<? extends HttpResponse<?>> exchange(HttpRequest<?> request, CloseableByteBody body, Thread blockedThread) {
            ((RawHttpClient) client).exchange(request, body, blockedThread)
        }

        @Override
        <I, O, E> Publisher<HttpResponse<O>> exchange(HttpRequest<I> request, Argument<O> bodyType, Argument<E> errorType) {
            client.exchange(request, bodyType, errorType)
        }

        @Override
        BlockingHttpClient toBlocking() {
            client.toBlocking()
        }

        @Override
        boolean isRunning() {
            client.running
        }

        @Override
        void close() {
            client.close()
        }
    }

    private static List<Throwable> causes(Throwable e) {
        List<Throwable> causes = []
        for (Throwable t = e; t != null && !causes.contains(t); t = t.cause) {
            causes << t
        }
        return causes
    }
}
