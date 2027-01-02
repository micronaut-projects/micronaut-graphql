from typing import Annotated

from jakarta.inject import Inject
from java.lang import Integer, Object, String
from micronaut.core.io import ResourceResolver
from micronaut.graphql.test import GraphQLTester
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Assertions, Test


@MicronautTest
class CatalogApiTest:

    tester: Annotated[GraphQLTester, Inject]
    resource_resolver: Annotated[ResourceResolver, Inject]

    @Test
    def test_the_schema_is_generated_from_the_methods(self) -> None:
        stream = self.resource_resolver.getResourceAsStream("classpath:META-INF/micronaut/graphql/generated/codeFirst/schema.graphqls").get()
        try:
            sdl = bytes(stream.readAllBytes()).decode("utf-8")
        finally:
            stream.close()
        assert "book(id: ID!): Book" in sdl, sdl
        assert "bookPage(first: Int, after: String): BookConnection!" in sdl, sdl
        assert 'recentBooks(limit: Int! = 2): [Book!]! @deprecated(reason: "Use books instead")' in sdl, sdl
        assert "\"A published book\"\ntype Book {" in sdl, sdl

    @Test
    def test_the_methods_resolve_the_schema(self) -> None:
        (self.tester.document("{ books(genre: SCIENCE_FICTION) { title summary label } }")
            .execute()
            .path("books[1].summary").entity(String).isEqualTo("Ancillary Justice (300000 sold)"))

        (self.tester.document("{ recentBooks { title } }")
            .execute()
            .path("recentBooks").entityList(Object).hasSize(2))

        (self.tester.document("{ recentBooks(limit: -1) { title } }")
            .execute()
            .errors()
            .satisfy(lambda errors: Assertions.assertEquals(1, errors.size(), str(errors))))

        (self.tester.document("{ bookPage(first: 1) { edges { node { title } cursor } pageInfo { hasNextPage endCursor } } }")
            .execute()
            .path("bookPage.edges[0].node.title").entity(String).isEqualTo("Excession"))

        (self.tester.document("mutation { addBook(input: {title: \"Provenance\", genre: SCIENCE_FICTION}) { id genre } }")
            .execute()
            .path("addBook.genre").entity(String).isEqualTo("SCIENCE_FICTION"))

    @Test
    def test_a_batched_field_resolves_the_books_of_a_selection_at_once(self) -> None:
        (self.tester.document("{ books { title salesRank } }")
            .execute()
            .path("books[1].salesRank").entity(Integer).isEqualTo(1))

    @Test
    def test_the_documentation_comments_describe_the_schema(self) -> None:
        stream = self.resource_resolver.getResourceAsStream("classpath:META-INF/micronaut/graphql/generated/codeFirst/schema.graphqls").get()
        try:
            sdl = bytes(stream.readAllBytes()).decode("utf-8")
        finally:
            stream.close()
        assert '"""\nA published novel.\n\nNovels are immutable.\n"""\ntype Novel {\n  "the title, such as `\\"Dune\\"`"\n  title: String!\n}' in sdl, sdl
        (self.tester.document("{ novels { title } }")
            .execute()
            .path("novels[0].title").entity(String).isEqualTo("Dune"))
