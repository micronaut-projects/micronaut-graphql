package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.graphql.InputValue
import io.micronaut.serde.annotation.Serdeable
// end::imports[]

// tag::clazz[]
@Serdeable
case class BookPatch(title: InputValue[String], pages: InputValue[Integer])
// end::clazz[]
