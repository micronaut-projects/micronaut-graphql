from typing import Annotated

from jakarta.inject import Inject
from java.lang import String
from micronaut.graphql.test import GraphQLTester
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test


@MicronautTest
class HeroApiTest:

    tester: Annotated[GraphQLTester, Inject]

    @Test
    def test_the_microprofile_annotations_resolve_the_schema(self) -> None:
        (self.tester.document("{ allHeroes { name team { name } } }")
            .execute()
            .path("allHeroes[1].team.name").entity(String).isEqualTo("X-Men"))

        (self.tester.document("{ superhero(name: \"Iron Man\") { name } }")
            .execute()
            .path("superhero.name").entity(String).isEqualTo("Iron Man"))

        (self.tester.document("{ greet }")
            .execute()
            .path("greet").entity(String).isEqualTo("Hello, heroes"))
