package io.micronaut.graphql.docs

import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.{assertEquals, assertTrue}
import org.junit.jupiter.api.Test

@MicronautTest
class CatalogApiTest @Inject() (tester: GraphQLTester):

  @Test
  def theSchemaIsGeneratedFromTheMethods(): Unit =
    val sdl = GeneratedSchema.sdl
    assertTrue(sdl.contains("book(id: ID!): Book"), sdl)
    assertTrue(sdl.contains("bookPage(first: Int, after: String): BookConnection!"), sdl)
    assertTrue(sdl.contains("""recentBooks(limit: Int! = 2): [Book!]! @deprecated(reason: "Use books instead")"""), sdl)
    assertTrue(sdl.contains("\"A published book\"\ntype Book {"), sdl)
    assertTrue(sdl.contains("books(genre: Genre): [Book!]!"), sdl)
    assertTrue(sdl.contains("input BookInput {\n  title: String!\n  genre: Genre\n}"), sdl)
    assertTrue(sdl.contains("enum Genre {"), sdl)

  @Test
  def theMethodsResolveTheSchema(): Unit =
    val books = tester.document("{ books(genre: SCIENCE_FICTION) { title genre summary label } }").execute()
    books.path("books[1].summary").entity(classOf[String]).isEqualTo("Ancillary Justice (300000 sold)")
    books.path("books[1].genre").entity(classOf[String]).isEqualTo("SCIENCE_FICTION")

    tester.document("{ recentBooks { title } }")
      .execute()
      .path("recentBooks").entityList(classOf[Object]).hasSize(2)

    tester.document("{ recentBooks(limit: -1) { title } }")
      .execute()
      .errors()
      .satisfy(errors => assertEquals(1, errors.size, errors.toString))

    tester.document("{ bookPage(first: 1) { edges { node { title } cursor } pageInfo { hasNextPage endCursor } } }")
      .execute()
      .path("bookPage.edges[0].node.title").entity(classOf[String]).isEqualTo("Excession")

    tester.document("""mutation { addBook(input: {title: "Provenance", genre: SCIENCE_FICTION}) { id genre } }""")
      .execute()
      .path("addBook.genre").entity(classOf[String]).isEqualTo("SCIENCE_FICTION")

  @Test
  def aBatchedFieldResolvesTheBooksOfASelectionAtOnce(): Unit =
    tester.document("{ books { title salesRank } }")
      .execute()
      .path("books[1].salesRank").entity(classOf[Integer]).isEqualTo(1)

  @Test
  def theDocumentationCommentsDescribeTheSchema(): Unit =
    val sdl = GeneratedSchema.sdl
    assertTrue(sdl.contains("\"\"\"\nA published novel.\n\nNovels are immutable.\n\"\"\"\ntype Novel {\n  \"the title, such as `\\\"Dune\\\"`\"\n  title: String!\n}"), sdl)
    tester.document("{ novels { title } }")
      .execute()
      .path("novels[0].title").entity(classOf[String]).isEqualTo("Dune")
