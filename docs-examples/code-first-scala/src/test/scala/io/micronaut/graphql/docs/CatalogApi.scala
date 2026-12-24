package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.graphql.annotation.{Argument, Batched, ContextValue, Field, GraphQLApi}
import io.micronaut.graphql.annotation.{GraphQLDeprecated, GraphQLDescription, GraphQLId, Mutation, Query, Source}
import io.micronaut.graphql.pagination.{Connection, DataConnections}
import org.jspecify.annotations.{NonNull, Nullable}

import java.util.Optional
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*
// end::imports[]

// tag::clazz[]
@GraphQLApi
class CatalogApi(bookRepository: BookRepository):

  @Query
  @GraphQLDescription("Lists the books, of one genre if given")
  @NonNull
  def books(@Nullable genre: Genre): java.util.List[Book @NonNull] =
    bookRepository.findAll().filter(book => genre == null || book.genre == genre).asJava

  @Query
  def book(@GraphQLId @NonNull id: String): Optional[Book] = bookRepository.findById(id).toJava

  // tag::page[]
  @Query
  @NonNull
  def bookPage(@Nullable first: Integer, @Nullable after: String): Connection[Book] =
    val pageable = DataConnections.pageable(first, after)
    DataConnections.of(bookRepository.findAll(pageable))
  // end::page[]

  @Mutation
  @NonNull
  def addBook(@NonNull input: BookInput): Book = bookRepository.save(input.title, input.genre)

  @Field
  @NonNull
  def summary(@Source book: Book): String = s"${book.title} (${book.sold} sold)"
  // end::clazz[]

  // tag::features[]
  @Query
  @GraphQLDeprecated("Use books instead")
  @NonNull
  def recentBooks(
    @Argument(defaultValue = "2") limit: Int,
    @ContextValue @Nullable tenant: String
  ): java.util.List[Book @NonNull] =
    require(limit >= 0, "limit cannot be negative")
    bookRepository.findAll().take(limit).asJava

  @Field(`type` = "Book")
  @NonNull
  def label(@Source book: Book): String = book.title
  // end::features[]

  // tag::batched[]
  @Field
  @Batched(maxBatchSize = 50)
  def salesRank(@Source books: java.util.List[Book]): java.util.Map[Book, Integer] =
    val bySales = bookRepository.findAll().sortBy(-_.sold)
    books.asScala.map(book => book -> Integer.valueOf(bySales.indexOf(book) + 1)).toMap.asJava
  // end::batched[]

  @Query
  @NonNull
  def novels(): java.util.List[Novel @NonNull] = java.util.List.of(Novel("Dune"))
