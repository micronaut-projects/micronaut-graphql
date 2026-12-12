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

import java.time.Duration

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
        expect:
        client.ticks(1000).take(2).collectList().block(Duration.ofSeconds(10)) == [1, 2]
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
}
