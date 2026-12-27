package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.graphql.annotation.{Argument, Field, Query, Source}
import org.jspecify.annotations.Nullable
// end::imports[]

// tag::clazz[]
trait ShelfContract:

  @Query
  def shelf(@Argument("first") @Nullable limit: Integer): java.util.List[Book]

  @Field
  def label(@Source book: Book, @Nullable upper: java.lang.Boolean): String
// end::clazz[]
