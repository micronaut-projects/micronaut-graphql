package io.micronaut.graphql.docs

import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

import java.time.Instant

@MicronautTest
class EditionClientTest @Inject() (client: EditionClient):

  @Test
  def nextEdition(): Unit =
    // tag::usage[]
    val published = Instant.parse("2026-12-25T10:15:30Z")
    val next = client.nextEdition(EpochSeconds(published)).instant
    // end::usage[]
    assertEquals(Instant.parse("2026-12-26T10:15:30Z"), next)
