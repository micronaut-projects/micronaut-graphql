from typing import Annotated

from jakarta.inject import Inject, Singleton
from java.lang import String
from java.util.concurrent.atomic import AtomicInteger
from micronaut.context.annotation import Property, Requires
from micronaut.context.event import (BeanCreatedEvent, BeanCreatedEventListener, BeanPreDestroyEvent,
                                     BeanPreDestroyEventListener)
from micronaut.graphql.test import GraphQLTester
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.dataloader.registries import ScheduledDataLoaderRegistry
from org.junit.jupiter.api import Test


@Singleton
@Requires(property="spec.name", value="DataLoaderRegistryFactoryTest")
class Registries(BeanCreatedEventListener[ScheduledDataLoaderRegistry],
                 BeanPreDestroyEventListener[ScheduledDataLoaderRegistry]):
    """Counts the registries created and pre-destroyed."""

    def __init__(self) -> None:
        self.created = AtomicInteger()
        self.closed = AtomicInteger()

    def onCreated(self, event: BeanCreatedEvent[ScheduledDataLoaderRegistry]) -> ScheduledDataLoaderRegistry:
        self.created.incrementAndGet()
        return event.getBean()

    def onPreDestroy(self, event: BeanPreDestroyEvent[ScheduledDataLoaderRegistry]) -> ScheduledDataLoaderRegistry:
        self.closed.incrementAndGet()
        return event.getBean()


@MicronautTest
@Property(name="spec.name", value="DataLoaderRegistryFactoryTest")
class DataLoaderRegistryFactoryTest:

    tester: Annotated[GraphQLTester, Inject]
    registries: Annotated[Registries, Inject]

    @Test
    def test_each_operation_has_a_registry_of_its_own_closed_when_it_ends(self) -> None:
        created = self.registries.created.get()
        closed = self.registries.closed.get()

        for _ in range(2):
            (self.tester.document("{ books { title author { name } } }")
                .execute()
                .path("books[0].author.name").entity(String).isEqualTo("Iain M. Banks"))

        assert self.registries.created.get() == created + 2
        assert self.registries.closed.get() == closed + 2
