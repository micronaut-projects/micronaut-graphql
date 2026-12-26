from typing import Annotated

from jakarta.inject import Inject
from micronaut.graphql.test import GraphQLTester
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Assertions, Test


@MicronautTest
class ErrorsTest:

    tester: Annotated[GraphQLTester, Inject]

    @Test
    def test_errors(self) -> None:
        # tag::errors[]
        (self.tester.document("{ books { title } partial }")
            .execute()
            .errors()
            .expect(lambda error: error.message() == "partial failed")  # <1>
            .filter(lambda error: error.classification() == "DataFetchingException")  # <2>
            .path("books").hasValue())

        (self.tester.document("{ nope }")
            .execute()
            .errors()
            .satisfy(lambda errors: Assertions.assertEquals("ValidationError", errors[0].classification())))  # <3>

        self.tester.document("{ books { title } }").executeAndVerify()  # <4>
        # end::errors[]

    @Test
    def test_resolved_error(self) -> None:
        (self.tester.document("mutation { updateBook(id: \"9\", patch: {pages: 1}) { title } }")
            .execute()
            .errors()
            .expect(lambda error: error.message() == "No such book")
            .verify())
