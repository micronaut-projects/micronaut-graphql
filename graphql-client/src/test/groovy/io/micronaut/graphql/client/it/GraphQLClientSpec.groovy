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
import io.micronaut.graphql.client.GraphQLClientException
import io.micronaut.graphql.client.GraphQLResponse
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.runtime.server.EmbeddedServer
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import org.reactivestreams.Subscription
import reactor.core.publisher.BaseSubscriber
import reactor.core.publisher.SignalType
import spock.util.concurrent.PollingConditions

import java.time.Duration
import java.util.OptionalInt
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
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
        variables == [kind: "variables", counts: [1, null], titles: ["t", null], input: [title: "t"], map: [a: 2, b: null]]
        variables.counts[0] instanceof Number
        variables.map.a instanceof Number
        variables.counts.size() == 2 && variables.counts[1] == null
        variables.map.containsKey("b") && variables.map.b == null
    }

    void "a null argument leaves out a variable with a default value"() {
        expect: "the default genre, FICTION, applies"
        client.search(null, null)*.title() == ["Excession"]
        client.search(null, Genre.HISTORY)*.title() == ["SPQR"]
        client.search("Exc", Genre.HISTORY).isEmpty()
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
            " micronaut.graphql.client.max-buffered-events sets"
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
            " micronaut.graphql.client.max-event-size sets"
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
        kind << ["empty-errors", "errors-not-a-list", "error-without-message", "data-not-an-object", "empty"]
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
        EmbeddedServer invalid = ApplicationContext.run(EmbeddedServer, [("micronaut.graphql.client." + property): value])

        when:
        invalid.applicationContext.getBean(LibraryClient).ticks(1).blockLast(Duration.ofSeconds(10))

        then:
        Exception e = thrown()
        causes(e).any { it instanceof IllegalArgumentException && it.message == "micronaut.graphql.client." + property + " must be positive: " + value }
        invalid.applicationContext.getBean(ConnectionRecorder).payloads.isEmpty()

        cleanup:
        invalid?.close()

        where:
        property              | value
        "max-buffered-events" | 0
        "max-event-size"      | -1
    }

    private static List<Throwable> causes(Throwable e) {
        List<Throwable> causes = []
        for (Throwable t = e; t != null && !causes.contains(t); t = t.cause) {
            causes << t
        }
        return causes
    }
}
