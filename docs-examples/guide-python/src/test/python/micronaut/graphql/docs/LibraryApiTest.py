from typing import Annotated

from jakarta.inject import Inject
from java.lang import Integer, String
from micronaut.graphql.test import GraphQLTester
from micronaut.context.annotation import Property
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test


@MicronautTest
@Property(name="graphql.execution.errors.show-messages-for", value="java.lang.IllegalArgumentException")  # the tests see why a mutation is rejected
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
    def test_a_book_of_an_unknown_author_is_rejected(self) -> None:
        (self.tester.document("mutation { addBook(input: {title: \"Dune\", pages: 412, authorId: \"herbert\"}) { id } }")
            .execute()
            .errors().expect(lambda error: "No author has the id herbert" in error.message())
            .verify())

        (self.tester.document("{ books { author { name } } }")
            .execute()
            .path("books[0].author.name").entity(String).isEqualTo("Iain M. Banks"))

    @Test
    def test_a_negative_limit_is_rejected(self) -> None:
        (self.tester.document("{ books(first: -1) { title } }")
            .execute()
            .errors().expect(lambda error: "first cannot be negative" in error.message())
            .verify())

    @Test
    def test_an_explicit_null_is_rejected(self) -> None:
        (self.tester.document("mutation { updateBook(id: \"1\", patch: {pages: null}) { pages } }")
            .execute()
            .errors().expect(lambda error: "cannot be null" in error.message())
            .verify())

        (self.tester.document("{ book(id: \"1\") { pages } }")
            .execute()
            .path("book.pages").entity(Integer).isEqualTo(451))

    @Test
    def test_an_omitted_input_field_keeps_the_current_value(self) -> None:
        response = self.tester.document("mutation { updateBook(id: \"2\", patch: {pages: 400}) { title pages } }").execute()
        response.path("updateBook.title").entity(String).isEqualTo("Ancillary Justice")
        response.path("updateBook.pages").entity(Integer).isEqualTo(400)
