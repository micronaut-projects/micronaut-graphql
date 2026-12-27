package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.graphql.client.GraphQLResponse
import io.micronaut.graphql.client.annotation.{GraphQLClient, GraphQLOperation, GraphQLPath, GraphQLVariable}
import org.jspecify.annotations.Nullable
import org.reactivestreams.Publisher

import java.util.concurrent.CompletableFuture
// end::imports[]

// tag::clazz[]
@GraphQLClient("library") // <1>
trait LibraryClient:

  @GraphQLOperation("{ books { id title pages } }") // <2>
  def books(): java.util.List[Book]

  @GraphQLOperation("query ($id: ID!) { book(id: $id) { id title pages } }") // <3>
  @Nullable
  def book(id: String): Book
  // end::clazz[]

  // tag::document[]
  @GraphQLOperation(documentName = "bookById") // <1>
  @Nullable
  def bookById(@GraphQLVariable("id") bookId: String): Book // <2>
  // end::document[]

  // tag::path[]
  @GraphQLOperation("query ($id: ID!) { book(id: $id) { title } }")
  @GraphQLPath("book.title")
  @Nullable
  def title(id: String): String
  // end::path[]

  // tag::mutation[]
  @GraphQLOperation("mutation ($input: BookInput!) { addBook(input: $input) { id title pages } }")
  def addBook(input: BookInput): Book
  // end::mutation[]

  // tag::response[]
  @GraphQLOperation("{ closed books { id title pages } }")
  @GraphQLPath("books")
  def booksOfClosedLibraryOrFail(): java.util.List[Book] // <1>

  @GraphQLOperation("{ closed books { id title pages } }")
  @GraphQLPath("books")
  def booksOfClosedLibrary(): GraphQLResponse[java.util.List[Book]] // <2>
  // end::response[]

  // tag::async[]
  @GraphQLOperation("{ books { id title pages } }")
  def booksAsync(): CompletableFuture[java.util.List[Book]]
  // end::async[]

  // tag::subscription[]
  @GraphQLOperation("subscription ($count: Int!) { ticks(count: $count) }")
  def ticks(count: Int): Publisher[Integer]
  // end::subscription[]
