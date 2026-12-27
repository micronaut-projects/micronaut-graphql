package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.graphql.annotation.GraphQLApi
import org.jspecify.annotations.Nullable

import java.util.Locale
import scala.jdk.CollectionConverters.*
// end::imports[]

// tag::clazz[]
@GraphQLApi
class ShelfApi extends ShelfContract:

  override def shelf(@Nullable limit: Integer): java.util.List[Book] = // <1>
    val shelf = List(Book("3", "Provenance", 447, "leckie"))
    Option(limit).fold(shelf)(shelf.take(_)).asJava

  override def label(book: Book, @Nullable upper: java.lang.Boolean): String =
    if Option(upper).exists(_.booleanValue) then book.title.toUpperCase(Locale.ROOT) else book.title
// end::clazz[]
