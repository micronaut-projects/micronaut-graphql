package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.serde.annotation.Serdeable
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Test
// end::imports[]

// tag::clazz[]
@MicronautTest
class BookTest @Inject() (tester: GraphQLTester):

  @Test
  def books(): Unit =
    tester.document("{ books { title pages } }")
      .execute()
      .path("books").entityList(classOf[BookSummary]).hasSize(2) // <1>
      .contains(BookSummary("Excession", 451))

  @Test
  def booksByName(): Unit =
    tester.documentName("books") // <2>
      .variable("first", 1)
      .execute()
      .path("books[0].title").entity(classOf[String]).isEqualTo("Excession")

@Serdeable
case class BookSummary(title: String, pages: Int)
// end::clazz[]
