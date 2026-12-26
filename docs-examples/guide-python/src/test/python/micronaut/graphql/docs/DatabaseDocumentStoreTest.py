from typing import Annotated

from jakarta.inject import Inject, Singleton
from micronaut.context.annotation import Property, Requires
from micronaut.http import HttpRequest
from micronaut.http.client import HttpClient
from micronaut.http.client.annotation import Client
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test

from .DocumentRepository import DocumentRepository


@MicronautTest
@Property(name="spec.name", value="DatabaseDocumentStoreTest")
@Property(name="graphql.persisted-documents.enabled", value="true")
class DatabaseDocumentStoreTest:

    client: Annotated[HttpClient, Inject, Client("/")]

    @Test
    def test_a_document_is_found_in_the_store(self) -> None:
        response = self.client.toBlocking().retrieve(HttpRequest.POST("/graphql", {"documentId": "first-book"}))
        assert "Excession" in response, response


@Singleton
@Requires(property="spec.name", value="DatabaseDocumentStoreTest")
class InMemoryDocuments(DocumentRepository):

    def __init__(self) -> None:
        self._documents = {"first-book": "{ books(first: 1) { title } }"}

    def find_body(self, id: str) -> str | None:
        return self._documents.get(id)
