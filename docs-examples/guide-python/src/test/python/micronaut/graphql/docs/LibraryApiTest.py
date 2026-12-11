from typing import Annotated

from jakarta.inject import Inject
from java.lang import Integer, String
from micronaut.graphql.test import GraphQLTester
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test


@MicronautTest
class LibraryApiTest:

    tester: Annotated[GraphQLTester, Inject]

    @Test
    def test_resolves_the_schema_with_the_annotated_methods(self) -> None:
        (self.tester.document("{ book(id: \"1\") { title author { name } } }")
            .execute()
            .path("book.author.name").entity(String).isEqualTo("Iain M. Banks"))

        (self.tester.document("mutation { addBook(input: {title: \"Provenance\", pages: 447, authorId: \"leckie\"}) "
                              "{ id author { name } } }")
            .execute()
            .path("addBook.author.name").entity(String).isEqualTo("Ann Leckie"))

    @Test
    def test_an_omitted_input_field_keeps_the_current_value(self) -> None:
        response = self.tester.document("mutation { updateBook(id: \"2\", patch: {pages: 400}) { title pages } }").execute()
        response.path("updateBook.title").entity(String).isEqualTo("Ancillary Justice")
        response.path("updateBook.pages").entity(Integer).isEqualTo(400)
