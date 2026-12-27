package io.micronaut.graphql.docs

// tag::imports[]
import com.fasterxml.jackson.annotation.{JsonTypeInfo, JsonTypeName}
import io.micronaut.serde.annotation.Serdeable
// end::imports[]

// tag::clazz[]
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "__typename") // <1>
@Serdeable
sealed trait Item

@JsonTypeName("Book") // <2>
@Serdeable
case class BookItem(title: String, pages: Int) extends Item

@JsonTypeName("Film")
@Serdeable
case class FilmItem(title: String, minutes: Int) extends Item
// end::clazz[]
