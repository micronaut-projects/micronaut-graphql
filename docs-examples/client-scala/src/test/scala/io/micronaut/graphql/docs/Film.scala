package io.micronaut.graphql.docs

import io.micronaut.serde.annotation.Serdeable

/** A film of the service. */
@Serdeable
case class Film(title: String, minutes: Int)
