package io.micronaut.graphql.docs

// tag::imports[]
import com.fasterxml.jackson.annotation.{JsonCreator, JsonValue}
import io.micronaut.serde.annotation.Serdeable

import java.time.Instant
// end::imports[]

// tag::clazz[]
@Serdeable
case class EpochSeconds(instant: Instant):

  @JsonValue
  def seconds: Long = instant.getEpochSecond // <2>

object EpochSeconds:

  @JsonCreator
  def of(seconds: Long): EpochSeconds = EpochSeconds(Instant.ofEpochSecond(seconds)) // <1>
// end::clazz[]
