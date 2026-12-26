from typing import Annotated

from jakarta.inject import Inject
from java.lang import Integer, String
from micronaut.graphql.test import GraphQLTester
from micronaut.http import HttpRequest
from micronaut.http.client import HttpClient
from micronaut.http.client.annotation import Client
from micronaut.security.authentication import Authentication
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test


@MicronautTest
class UserApiTest:

    client: Annotated[HttpClient, Inject, Client("/")]
    tester: Annotated[GraphQLTester, Inject]

    @Test
    def test_a_resolver_takes_the_user_of_the_request(self) -> None:
        root = self._query("root", "{ account { owner balance } }")
        assert "\"owner\":\"root\"" in root and "\"balance\":100" in root, root
        assert "UNAUTHORIZED" in self._query(None, "{ account { owner } }")
        assert "\"greeting\":\"Hello\"" in self._query(None, "{ greeting }")
        assert "\"greeting\":\"Hello alice\"" in self._query("alice", "{ greeting }")

    @Test
    def test_only_an_administrator_may_read_the_balance_of_an_account(self) -> None:
        alice = self._query("alice", "{ account { owner balance } }")
        assert "\"owner\":\"alice\"" in alice and "\"balance\":null" in alice and "FORBIDDEN" in alice, alice

    @Test
    def test_a_field_that_takes_the_user_needs_one(self) -> None:
        assert "\"me\":\"alice\"" in self._query("alice", "{ me }")
        assert "UNAUTHORIZED" in self._query(None, "{ me }")

    @Test
    def test_the_tester_runs_requests_as_a_user(self) -> None:
        # tag::users[]
        (self.tester.document("{ accounts }")  # <1>
            .execute()
            .errors()
            .expect(lambda error: error.classification() == "UNAUTHORIZED"))

        (self.tester.withUser("root", "ADMIN")  # <2>
            .document("{ accounts }")
            .execute()
            .path("accounts").entity(Integer).isEqualTo(42))

        (self.tester.withUser(Authentication.build("alice", ["USER"]))  # <3>
            .document("{ whoami }")
            .execute()
            .path("whoami").entity(String).isEqualTo("alice"))
        # end::users[]

    def _query(self, user: str | None, document: str) -> str:
        request = HttpRequest.POST("/graphql", {"query": document})
        if user is not None:
            request.basicAuth(user, "secret")
        return self.client.toBlocking().retrieve(request)
