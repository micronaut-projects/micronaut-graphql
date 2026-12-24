package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.serde.annotation.Serdeable
// end::imports[]

// tag::clazz[]
@Serdeable
case class Book(id: String, title: String, pages: Int, authorId: String)
// end::clazz[]
