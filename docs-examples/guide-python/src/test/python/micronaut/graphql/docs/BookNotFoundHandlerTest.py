from typing import Annotated

from jakarta.inject import Inject
from micronaut.context.annotation import Property
from micronaut.graphql.test import GraphQLTester
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test


@MicronautTest
@Property(name="spec.name", value="BookNotFoundHandlerTest")
class BookNotFoundHandlerTest:

    tester: Annotated[GraphQLTester, Inject]

    @Test
    def test_the_handler_reports_the_error_with_the_path_of_the_field(self) -> None:
        (self.tester.document("mutation { updateBook(id: \"9\", patch: {pages: 1}) { title } }")
            .execute()
            .errors()
            .expect(lambda error: error.message() == "No such book: 9"
                    and list(error.path()) == ["updateBook"]
                    and not error.locations().isEmpty()
                    and error.classification() == "DataFetchingException")
            .verify())
