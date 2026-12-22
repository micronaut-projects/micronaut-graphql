import json as json_module
from contextlib import closing
from typing import Annotated

from jakarta.inject import Inject
from java.lang import Integer, String
from micronaut.graphql.test import GraphQLTester
from micronaut.http import HttpRequest
from micronaut.http.client import HttpClient
from micronaut.http.client.annotation import Client
from micronaut.json import JsonMapper
from micronaut.runtime.server import EmbeddedServer
from micronaut.security.authentication import Authentication
from micronaut.test.extensions.junit5.annotation import MicronautTest
from micronaut.websocket import WebSocketClient
from org.junit.jupiter.api import Test
from reactor.core.publisher import Mono

from .GraphQLWsTestClient import GraphQLWsTestClient


@MicronautTest
class UserApiTest:

    client: Annotated[HttpClient, Inject, Client("/")]
    server: Annotated[EmbeddedServer, Inject]
    json: Annotated[JsonMapper, Inject]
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
    def test_the_user_of_a_graphql_ws_connection_is_that_of_its_token(self) -> None:
        assert "\"me\":\"alice\"" in self._query("alice", "{ me }")
        assert "\"me\":null" in self._query(None, "{ me }")
        assert "\"me\":\"alice\"" in self._operation("token-alice", "{ me }")
        self._assert_no_user(self._operation("token-unknown", "{ me }"))
        self._assert_no_user(self._operation(42, "{ me }"))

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

    @staticmethod
    def _assert_no_user(message: str) -> None:
        # no user for me, and no errors, as a failed resolver would also give null
        payload = json_module.loads(str(message))["payload"]
        assert payload["data"]["me"] is None, message
        assert "errors" not in payload, message

    def _operation(self, token: object, query: str) -> str:
        """Returns the first message the server answers an operation with, on a new graphql-ws connection."""
        with (closing(self.server.getApplicationContext().createBean(WebSocketClient, self.server.getURI())) as client,
              closing(Mono.from_(client.connect(GraphQLWsTestClient, "/graphql-ws")).block()) as ws):
            ws.send(self.json.writeValueAsString({"type": "connection_init", "payload": {"token": token}}))
            assert "connection_ack" in ws.next()
            ws.send(self.json.writeValueAsString({"id": "1", "type": "subscribe", "payload": {"query": query}}))
            return ws.next()
