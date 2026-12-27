package io.micronaut.graphql.docs

import io.micronaut.context.annotation.Property
import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Test

@MicronautTest
// the tests see why a mutation is rejected
@Property(name = "graphql.execution.errors.show-messages-for", value = "java.lang.IllegalArgumentException")
class LibraryApiTest @Inject() (tester: GraphQLTester):

  @Test
  def resolvesTheSchemaWithTheAnnotatedMethods(): Unit =
    tester.document("""{ book(id: "1") { title author { name } } }""")
      .execute()
      .path("book.author.name").entity(classOf[String]).isEqualTo("Iain M. Banks")

    tester.document("""mutation { addBook(input: {title: "Provenance", pages: 447, authorId: "leckie"}) { id author { name } } }""")
      .execute()
      .path("addBook.author.name").entity(classOf[String]).isEqualTo("Ann Leckie")

  @Test
  def aBookOfAnUnknownAuthorIsRejected(): Unit =
    expectError(
      """mutation { addBook(input: {title: "Dune", pages: 412, authorId: "herbert"}) { id } }""",
      "No author has the id herbert"
    )

    tester.document("{ books { author { name } } }")
      .execute()
      .path("books[0].author.name").entity(classOf[String]).isEqualTo("Iain M. Banks")

  @Test
  def aNegativeLimitIsRejected(): Unit =
    expectError("{ books(first: -1) { title } }", "first cannot be negative")

  @Test
  def anExplicitNullIsRejected(): Unit =
    expectError("""mutation { updateBook(id: "1", patch: {pages: null}) { pages } }""", "cannot be null")

    tester.document("""{ book(id: "1") { pages } }""")
      .execute()
      .path("book.pages").entity(classOf[Integer]).isEqualTo(451)

  @Test
  def anOmittedInputFieldKeepsTheCurrentValue(): Unit =
    val response = tester.document("""mutation { updateBook(id: "2", patch: {pages: 400}) { title pages } }""")
      .execute()
    response.path("updateBook.title").entity(classOf[String]).isEqualTo("Ancillary Justice")
    response.path("updateBook.pages").entity(classOf[Integer]).isEqualTo(400)

  private def expectError(document: String, message: String): Unit =
    tester.document(document)
      .execute()
      .errors()
      .expect(error => error.message.contains(message))
      .verify()
