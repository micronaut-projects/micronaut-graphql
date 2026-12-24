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
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import reactor.core.publisher.Flux
import java.time.Duration
// end::imports[]

// tag::clazz[]
@MicronautTest
class LibraryClientTest {

    @Inject
    lateinit var client: LibraryClient // <1>

    @Test
    fun books() {
        assertEquals(Book("1", "Excession", 451), client.books()[0])
        assertEquals("Ancillary Justice", client.book("2")?.title)
        assertNull(client.book("42"))
    }
// end::clazz[]

    @Inject
    lateinit var branchClient: BranchLibraryClient

    @Inject
    lateinit var branchFilter: BranchFilter

    @Test
    fun filterOfOneClient() {
        val before = branchFilter.requests.get()
        client.books()
        branchClient.books()
        assertEquals(before + 1, branchFilter.requests.get())
    }

    @Inject
    lateinit var operationFilter: OperationFilter

    @Test
    fun filterReadsTheOperation() {
        operationFilter.operations.clear()
        branchClient.books()
        assertEquals(listOf("query anonymous"), operationFilter.operations)
    }

    @Test
    fun bookById() {
        assertEquals("Excession", client.bookById("1")?.title)
        assertEquals("Excession", client.title("1"))
    }

    @Test
    fun addBook() {
        val book = client.addBook(BookInput("Leviathan Wakes", 592))
        assertEquals("Leviathan Wakes", client.book(book.id)?.title)
    }

    @Test
    fun asynchronous() {
        runBlocking {
            assertEquals("Excession", client.booksAsync()[0].title)
        }
    }

    @Test
    fun flow() {
        runBlocking {
            assertEquals("Excession", client.booksFlow().toList()[0].title)
            assertEquals(listOf(1, 2, 3), client.ticksFlow(3).toList())
        }
    }

    @Test
    fun errors() {
        // tag::errors[]
        val response = client.booksOfClosedLibrary() // <1>
        assertEquals("closed", response.errors()[0].pathString())
        assertEquals("Excession", response.data()!![0].title)
        // end::errors[]
    }

    @Test
    fun exception() {
        // tag::exception[]
        val e = assertThrows<GraphQLClientException> {
            client.booksOfClosedLibraryOrFail() // <1>
        }
        assertEquals("closed", e.errors[0].pathString())
        // end::exception[]
    }

    @Test
    fun subscription() {
        // tag::subscription[]
        val ticks = Flux.from(client.ticks(3))
            .collectList()
            .block(Duration.ofSeconds(10))
        assertEquals(listOf(1, 2, 3), ticks)
        // end::subscription[]
    }
// tag::clazz[]
}
// end::clazz[]
