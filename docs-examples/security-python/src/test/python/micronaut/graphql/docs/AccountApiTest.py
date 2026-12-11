from typing import Annotated

from jakarta.inject import Inject
from micronaut.http import HttpRequest
from micronaut.http.client import HttpClient
from micronaut.http.client.annotation import Client
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test


@MicronautTest
class AccountApiTest:

    client: Annotated[HttpClient, Inject, Client("/")]

    @Test
    def test_anyone_may_query_hello(self) -> None:
        assert "\"hello\":\"world\"" in self._query(None, "{ hello }")

    @Test
    def test_only_an_administrator_may_query_accounts(self) -> None:
        assert "UNAUTHORIZED" in self._query(None, "{ accounts }")
        assert "FORBIDDEN" in self._query("alice", "{ accounts }")
        assert "\"accounts\":42" in self._query("root", "{ accounts }")

    def _query(self, user: str | None, document: str) -> str:
        request = HttpRequest.POST("/graphql", {"query": document})
        if user is not None:
            request.basicAuth(user, "secret")
        return self.client.toBlocking().retrieve(request)
