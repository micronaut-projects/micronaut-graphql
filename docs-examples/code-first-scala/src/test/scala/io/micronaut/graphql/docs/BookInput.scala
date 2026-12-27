package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.serde.annotation.Serdeable
import org.jspecify.annotations.{NonNull, Nullable}
// end::imports[]

// tag::clazz[]
@Serdeable
case class BookInput(@NonNull title: String, @Nullable genre: Genre)
// end::clazz[]
