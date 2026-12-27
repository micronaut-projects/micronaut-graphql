package io.micronaut.graphql.docs

import io.micronaut.graphql.annotation.{GraphQLApi, Mutation, Query, Subscription}
import org.jspecify.annotations.Nullable
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import scala.jdk.CollectionConverters.*

/** The service that the client calls, in the same application for the tests. */
@GraphQLApi
class LibraryApi:

  private val library = ConcurrentHashMap(java.util.Map.of(
    "1", Book("1", "Excession", 451),
    "2", Book("2", "Ancillary Justice", 386)
  ))
  private val lastId = AtomicInteger(library.size)

  @Query
  def books(): java.util.List[Book] = library.values.asScala.toSeq.sortBy(_.id).asJava

  @Query
  @Nullable
  def book(id: String): Book = library.get(id)

  @Query
  @Nullable
  def closed(): String = throw IllegalStateException("The library is closed")

  @Query
  def items(): java.util.List[Object] = java.util.List.of(Book("1", "Excession", 451), Film("Alien", 117))

  @Mutation
  def addBook(input: BookInput): Book =
    val book = Book(s"${lastId.incrementAndGet()}", input.title, input.pages)
    library.put(book.id, book)
    book

  @Subscription
  def ticks(count: Int): Publisher[Integer] = Flux.range(1, count)
