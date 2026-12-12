from typing import Annotated

from jakarta.inject import Inject, Provider
from java.lang import String
from micronaut.context.annotation import Property
from micronaut.graphql.test import GraphQLTester
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.dataloader.registries import ScheduledDataLoaderRegistry
from org.junit.jupiter.api import Assertions, Test


@MicronautTest
@Property(name="spec.name", value="DataLoaderRegistryFactoryTest")
class DataLoaderRegistryFactoryTest:

    tester: Annotated[GraphQLTester, Inject]
    registries: Annotated[Provider[ScheduledDataLoaderRegistry], Inject]

    @Test
    def test_each_operation_has_a_registry_of_its_own(self) -> None:
        Assertions.assertNotSame(self.registries.get(), self.registries.get())

        (self.tester.document("{ books { title author { name } } }")
            .execute()
            .path("books[0].author.name").entity(String).isEqualTo("Iain M. Banks"))
