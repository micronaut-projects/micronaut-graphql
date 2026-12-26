from typing import Annotated

from jakarta.inject import Inject
from micronaut.context.annotation import Property
from micronaut.graphql.test import GraphQLTester
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test


@MicronautTest
@Property(name="spec.name", value="BookErrorsTest")
class BookErrorsTest:

    tester: Annotated[GraphQLTester, Inject]

    @Test
    def test_a_method_takes_the_environment_of_the_field_that_failed(self) -> None:
        (self.tester.document("mutation { updateBook(id: \"9\", patch: {pages: 1}) { title } }")
            .execute()
            .errors()
            .expect(lambda error: error.message() == "No book 9"
                    and list(error.path()) == ["updateBook"]
                    and error.classification() == "DataFetchingException")
            .verify())

    @Test
    def test_a_method_returns_several_errors(self) -> None:
        (self.tester.document("{ invalidBook { title } }")
            .execute()
            .errors()
            .satisfy(self._several_errors))

    @staticmethod
    def _several_errors(errors) -> None:
        assert [error.message() for error in errors] == ["The title is blank", "The pages are negative"]
        for error in errors:
            assert list(error.path()) == ["invalidBook"]
            assert error.locations().size() == 1
