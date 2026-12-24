package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.graphql.annotation.{GraphQLDescription, GraphQLId}
import io.micronaut.serde.annotation.Serdeable
import org.jspecify.annotations.{NonNull, Nullable}

import java.time.LocalDate
// end::imports[]

// tag::clazz[]
@Serdeable
@GraphQLDescription("A published book")
case class Book(
  @GraphQLId @NonNull id: String,
  @NonNull title: String,
  @Nullable genre: Genre,
  @Nullable published: LocalDate,
  sold: Long
)
// end::clazz[]
