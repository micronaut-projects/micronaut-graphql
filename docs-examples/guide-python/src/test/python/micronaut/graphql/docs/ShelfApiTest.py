from typing import Annotated

from jakarta.inject import Inject
from java.lang import String
from micronaut.graphql.test import GraphQLTester
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test


@MicronautTest
class ShelfApiTest:

    tester: Annotated[GraphQLTester, Inject]

    @Test
    def test_the_contract_binds_the_methods_of_its_implementation(self) -> None:
        (self.tester.document("{ shelf(first: 1) { label(upper: true) } }")
            .execute()
            .path("shelf[0].label").entity(String).isEqualTo("PROVENANCE"))

    @Test
    def test_the_argument_has_the_name_that_the_contract_gives_it(self) -> None:
        (self.tester.document("{ shelf(first: 0) { title } }")
            .execute()
            .path("shelf").entityList(String).hasSize(0))
