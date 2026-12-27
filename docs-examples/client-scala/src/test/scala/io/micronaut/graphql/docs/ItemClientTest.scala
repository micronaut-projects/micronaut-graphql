package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
// end::imports[]

// tag::clazz[]
@MicronautTest
class ItemClientTest @Inject() (client: ItemClient):

  @Test
  def items(): Unit =
    assertEquals(java.util.List.of(BookItem("Excession", 451), FilmItem("Alien", 117)), client.items())
// end::clazz[]
