# tag::imports[]
from java.util.concurrent import CompletableFuture
from jakarta.inject import Singleton
from micronaut.context.annotation import Requires
from micronaut.graphql import DataLoaderRegistrar, GraphQLRequest
from org.dataloader import BatchLoader, DataLoaderFactory, DataLoaderRegistry

from .Author import Author
# end::imports[]


@Requires(property="spec.name", value="AuthorDataLoaderRegistrarTest")
# tag::clazz[]
@Singleton
class AuthorDataLoaderRegistrar(DataLoaderRegistrar):

    _authors = {
        "banks": Author("banks", "Iain M. Banks"),
        "leckie": Author("leckie", "Ann Leckie"),
    }

    def registerDataLoaders(self, registry: DataLoaderRegistry, request: GraphQLRequest) -> None:
        loader: BatchLoader = lambda ids: CompletableFuture.completedFuture(
            [self._authors.get(str(author_id)) for author_id in ids]
        )
        registry.register("authorById", DataLoaderFactory.newDataLoader(loader))
# end::clazz[]
