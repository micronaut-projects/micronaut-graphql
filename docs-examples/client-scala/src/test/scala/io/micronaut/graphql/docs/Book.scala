package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.serde.annotation.Serdeable
// end::imports[]

// tag::clazz[]
@Serdeable // <1>
case class Book(id: String, title: String, pages: Int)
// end::clazz[]
