package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.graphql.client.GraphQLClientException
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.{assertEquals, assertNull, assertThrows}
import org.junit.jupiter.api.Test
import reactor.core.publisher.Flux

import java.time.Duration
import scala.compiletime.uninitialized
// end::imports[]

// tag::clazz[]
@MicronautTest
class LibraryClientTest @Inject() (client: LibraryClient): // <1>

  @Test
  def books(): Unit =
    assertEquals(Book("1", "Excession", 451), client.books().get(0))
    assertEquals("Ancillary Justice", client.book("2").title)
    assertNull(client.book("42"))
  // end::clazz[]

  @Inject
  var branchClient: BranchLibraryClient = uninitialized

  @Inject
  var branchFilter: BranchFilter = uninitialized

  @Test
  def filterOfOneClient(): Unit =
    val before = branchFilter.requests.get()
    client.books()
    assertEquals(before, branchFilter.requests.get())
    branchClient.books()
    assertEquals(before + 1, branchFilter.requests.get())

  @Test
  def bookById(): Unit =
    assertEquals("Excession", client.bookById("1").title)
    assertEquals("Excession", client.title("1"))

  @Test
  def addBook(): Unit =
    val book = client.addBook(BookInput("Leviathan Wakes", 592))
    assertEquals("Leviathan Wakes", client.book(book.id).title)

  @Test
  def asynchronous(): Unit =
    assertEquals("Excession", client.booksAsync().get().get(0).title)

  @Test
  def errors(): Unit =
    // tag::errors[]
    val response = client.booksOfClosedLibrary() // <1>
    assertEquals("closed", response.errors.get(0).pathString)
    assertEquals("Excession", response.data.get(0).title)
    // end::errors[]

  @Test
  def exception(): Unit =
    // tag::exception[]
    val e = assertThrows(classOf[GraphQLClientException], () => client.booksOfClosedLibraryOrFail()) // <1>
    assertEquals("closed", e.getErrors.get(0).pathString)
    // end::exception[]

  @Test
  def subscription(): Unit =
    // tag::subscription[]
    val ticks = Flux.from(client.ticks(3))
      .collectList()
      .block(Duration.ofSeconds(10))
    assertEquals(java.util.List.of(1, 2, 3), ticks)
    // end::subscription[]
