package io.micronaut.graphql.docs

// tag::clazz[]
class BookNotFoundException(val id: String) extends RuntimeException(s"No book $id")
// end::clazz[]
