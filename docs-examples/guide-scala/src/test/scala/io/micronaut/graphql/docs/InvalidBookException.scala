package io.micronaut.graphql.docs

// tag::clazz[]
class InvalidBookException(val violations: Seq[String]) extends RuntimeException(violations.mkString(", "))
// end::clazz[]
