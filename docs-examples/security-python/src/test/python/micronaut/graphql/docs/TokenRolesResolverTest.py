from contextlib import closing
from typing import Annotated

from jakarta.inject import Inject
from micronaut.json import JsonMapper
from micronaut.runtime.server import EmbeddedServer
from micronaut.test.extensions.junit5.annotation import MicronautTest
from micronaut.websocket import WebSocketClient
from org.junit.jupiter.api import Test
from reactor.core.publisher import Mono

from .GraphQLWsTestClient import GraphQLWsTestClient


@MicronautTest
class TokenRolesResolverTest:

    server: Annotated[EmbeddedServer, Inject]
    json: Annotated[JsonMapper, Inject]

    @Test
    def test_a_graphql_ws_connection_has_the_roles_of_the_token_of_its_connection_init_message(self) -> None:
        assert "\"accounts\":42" in self._operation("token-root", "{ accounts }")
        assert "FORBIDDEN" in self._operation("token-alice", "{ accounts }")
        assert "UNAUTHORIZED" in self._operation("token-unknown", "{ accounts }")

    def _operation(self, token: str, query: str) -> str:
        """Returns the first message the server answers an operation with, on a new graphql-ws connection."""
        with (closing(self.server.getApplicationContext().createBean(WebSocketClient, self.server.getURI())) as client,
              closing(Mono.from_(client.connect(GraphQLWsTestClient, "/graphql-ws")).block()) as ws):
            ws.send(self.json.writeValueAsString({"type": "connection_init", "payload": {"token": token}}))
            assert "connection_ack" in ws.next()
            ws.send(self.json.writeValueAsString({"id": "1", "type": "subscribe", "payload": {"query": query}}))
            return ws.next()
