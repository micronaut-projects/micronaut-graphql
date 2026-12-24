package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.serde.annotation.Serdeable
// end::imports[]

// tag::clazz[]
@Serdeable
case class Author(id: String, name: String)
// end::clazz[]
