# tag::imports[]
from dataclasses import dataclass
from typing import Annotated

from jakarta.inject import Inject
from java.lang import String
from micronaut.graphql.test import GraphQLTester
from micronaut.serde.annotation import Serdeable
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test
# end::imports[]


# tag::clazz[]
@MicronautTest
class BookTest:

    tester: Annotated[GraphQLTester, Inject]

    @Test
    def test_books(self) -> None:
        (self.tester.document("{ books { title pages } }")
            .execute()
            .path("books").entityList(BookSummary).hasSize(2)  # <1>
            .contains(BookSummary("Excession", 451)))

    @Test
    def test_books_by_name(self) -> None:
        (self.tester.documentName("books")  # <2>
            .variable("first", 1)
            .execute()
            .path("books[0].title").entity(String).isEqualTo("Excession"))


@Serdeable
@dataclass(frozen=True)
class BookSummary:
    title: str
    pages: int
# end::clazz[]
