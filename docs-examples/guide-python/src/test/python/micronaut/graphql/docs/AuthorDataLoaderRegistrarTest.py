from typing import Annotated

from jakarta.inject import Inject
from micronaut.context.annotation import Property
from micronaut.graphql import GraphQLRequest
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.dataloader import DataLoaderRegistry
from org.junit.jupiter.api import Test

from .AuthorDataLoaderRegistrar import AuthorDataLoaderRegistrar


@MicronautTest
@Property(name="spec.name", value="AuthorDataLoaderRegistrarTest")
class AuthorDataLoaderRegistrarTest:

    registrar: Annotated[AuthorDataLoaderRegistrar, Inject]

    @Test
    def test_loads_authors_from_registrar(self) -> None:
        registry = DataLoaderRegistry()
        self.registrar.registerDataLoaders(registry, GraphQLRequest.builder("{}").build())
        loader = registry.getDataLoader("authorById")
        future = loader.load("banks")
        registry.dispatchAllWithCount()
        assert future.join().name == "Iain M. Banks"
