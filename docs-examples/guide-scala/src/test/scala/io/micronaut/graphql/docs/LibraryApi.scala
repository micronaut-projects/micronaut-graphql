package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.graphql.annotation.{Batched, Field, GraphQLApi, Mutation, Query, Source}
import org.jspecify.annotations.Nullable

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import scala.jdk.CollectionConverters.*
// end::imports[]

// tag::clazz[]
@GraphQLApi // <1>
class LibraryApi:

  private val authors = Map(
    "banks" -> Author("banks", "Iain M. Banks"),
    "leckie" -> Author("leckie", "Ann Leckie")
  )
  private val library = ConcurrentHashMap(java.util.Map.of(
    "1", Book("1", "Excession", 451, "banks"),
    "2", Book("2", "Ancillary Justice", 386, "leckie")
  ))
  private val lastId = AtomicInteger(2)

  @Query // <2>
  def books(@Nullable first: Integer): java.util.List[Book] =
    require(first == null || first >= 0, "first cannot be negative")
    val sorted = library.values.asScala.toSeq.sortBy(_.id)
    (if first == null then sorted else sorted.take(first)).asJava

  @Query
  @Nullable
  def book(id: String): Book = library.get(id)

  @Mutation
  def addBook(input: BookInput): Book = // <3>
    require(authors.contains(input.authorId), s"No author has the id ${input.authorId}")
    val book = Book(s"${lastId.incrementAndGet()}", input.title, input.pages, input.authorId)
    library.put(book.id, book)
    book

  @Field // <4>
  @Batched
  def author(@Source books: java.util.List[Book]): java.util.Map[Book, Author] =
    books.asScala.map(book => book -> authors(book.authorId)).toMap.asJava
  // end::clazz[]

  // tag::patch[]
  @Mutation
  def updateBook(id: String, patch: BookPatch): Book =
    require(
      !patch.title.isNull && !patch.pages.isNull,
      "A book's title and pages cannot be null: omit them to keep them"
    )
    // atomically, so that a concurrent patch of the other field is not lost
    library.compute(id, (_, book) =>
      if book == null then throw BookNotFoundException(id)
      book.copy(
        title = patch.title.orElse(book.title), // an omitted value keeps the current one
        pages = patch.pages.orElse(book.pages)
      )
    )
  // end::patch[]
