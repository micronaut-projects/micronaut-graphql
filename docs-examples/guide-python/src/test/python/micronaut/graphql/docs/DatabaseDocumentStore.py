# tag::imports[]
from typing import Annotated

from jakarta.inject import Named, Singleton
from java.util.concurrent import CompletableFuture, CompletionStage, ExecutorService
from micronaut.context.annotation import Requires
from micronaut.graphql.persisted import PersistedDocumentStore
from micronaut.scheduling import TaskExecutors

from .DocumentRepository import DocumentRepository
# end::imports[]


@Requires(property="spec.name", value="DatabaseDocumentStoreTest")
# tag::clazz[]
@Singleton
class DatabaseDocumentStore(PersistedDocumentStore):

    def __init__(self, repository: DocumentRepository,
                 blocking: Annotated[ExecutorService, Named(TaskExecutors.BLOCKING)]) -> None:
        self._repository = repository
        self._blocking = blocking

    def find(self, id: str) -> CompletionStage[str | None]:
        return CompletableFuture.supplyAsync(lambda: self._repository.find_body(id), self._blocking)
# end::clazz[]
