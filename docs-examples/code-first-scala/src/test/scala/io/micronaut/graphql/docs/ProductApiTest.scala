package io.micronaut.graphql.docs

import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@MicronautTest
class ProductApiTest @Inject() (tester: GraphQLTester):

  @Test
  def theDirectivesAreDefinedAndApplied(): Unit =
    val sdl = GeneratedSchema.sdl
    assertTrue(sdl.contains("directive @key(fields: String!) repeatable on OBJECT | INTERFACE"), sdl)
    assertTrue(sdl.contains("type Product @key(fields: \"id\") {\n  id: ID!\n  name: String!\n}"), sdl)

  @Test
  def theProductIsQueried(): Unit =
    tester.document("""{ product(id: "1") { name } }""")
      .execute()
      .path("product.name").entity(classOf[String]).isEqualTo("Kettle")
