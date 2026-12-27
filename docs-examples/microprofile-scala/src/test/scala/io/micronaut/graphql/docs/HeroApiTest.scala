package io.micronaut.graphql.docs

import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Test

@MicronautTest
class HeroApiTest @Inject() (tester: GraphQLTester):

  @Test
  def theMicroProfileAnnotationsResolveTheSchema(): Unit =
    tester.document("{ allHeroes { name team { name } } }")
      .execute()
      .path("allHeroes[1].team.name").entity(classOf[String]).isEqualTo("X-Men")

    tester.document("""{ superhero(name: "Iron Man") { name } }""")
      .execute()
      .path("superhero.name").entity(classOf[String]).isEqualTo("Iron Man")

    tester.document("{ greet }")
      .execute()
      .path("greet").entity(classOf[String]).isEqualTo("Hello, heroes")
