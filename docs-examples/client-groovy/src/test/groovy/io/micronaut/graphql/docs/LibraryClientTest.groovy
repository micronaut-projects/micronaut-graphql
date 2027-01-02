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
package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.graphql.client.GraphQLClientException
import io.micronaut.graphql.client.GraphQLResponse
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import reactor.core.publisher.Flux
import spock.lang.Specification

import java.time.Duration
// end::imports[]

// tag::clazz[]
@MicronautTest
class LibraryClientTest extends Specification {

    @Inject
    LibraryClient client // <1>

    void "books are queried"() {
        expect:
        client.books()[0] == new Book("1", "Excession", 451)
        client.book("2").title() == "Ancillary Justice"
        client.book("42") == null
    }
// end::clazz[]

    @Inject
    BranchLibraryClient branchClient

    @Inject
    BranchFilter branchFilter

    void "a filter bound to one client applies to its requests alone"() {
        given:
        int before = branchFilter.requests.get()

        when:
        client.books()
        branchClient.books()

        then:
        branchFilter.requests.get() == before + 1
    }

    @Inject
    OperationFilter operationFilter

    void "a filter reads the type and the name of an operation"() {
        given:
        operationFilter.operations.clear()

        when:
        branchClient.books()

        then:
        operationFilter.operations == ["query anonymous"]
    }

    void "a book is queried with a document file, and a path"() {
        expect:
        client.bookById("1").title() == "Excession"
        client.title("1") == "Excession"
    }

    void "a book is added"() {
        when:
        Book book = client.addBook(new BookInput("Leviathan Wakes", 592))

        then:
        client.book(book.id()).title() == "Leviathan Wakes"
    }

    void "books are queried asynchronously"() {
        expect:
        client.booksAsync().get()[0].title() == "Excession"
    }

    void "the errors come with the data"() {
        when:
        // tag::errors[]
        GraphQLResponse<List<Book>> response = client.booksOfClosedLibrary() // <1>
        // end::errors[]

        then:
        response.errors()[0].pathString() == "closed"
        response.data()[0].title() == "Excession"
    }

    void "the errors fail the method"() {
        when:
        // tag::exception[]
        client.booksOfClosedLibraryOrFail() // <1>
        // end::exception[]

        then:
        GraphQLClientException e = thrown()
        e.errors[0].pathString() == "closed"
    }

    void "a subscription gives the ticks"() {
        when:
        // tag::subscription[]
        List<Integer> ticks = Flux.from(client.ticks(3))
                .collectList()
                .block(Duration.ofSeconds(10))
        // end::subscription[]

        then:
        ticks == [1, 2, 3]
    }
// tag::clazz[]
}
// end::clazz[]
