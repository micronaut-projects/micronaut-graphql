from typing import Annotated

from jakarta.inject import Inject
from java.lang import Integer
from micronaut.graphql.test import GraphQLTester
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test


@MicronautTest
class SubscriptionTest:

    tester: Annotated[GraphQLTester, Inject]

    @Test
    def test_ticks(self) -> None:
        # tag::subscription[]
        responses = (self.tester.document("subscription { ticks }")
                     .executeSubscription()
                     .take(3))
        # end::subscription[]
        assert len(responses) == 3
        responses[2].path("ticks").entity(Integer).isEqualTo(3)
