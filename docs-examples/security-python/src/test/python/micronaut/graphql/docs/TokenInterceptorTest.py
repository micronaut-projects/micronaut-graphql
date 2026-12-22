from contextlib import closing
from typing import Annotated

from graphql import GraphQLContext
from jakarta.inject import Inject, Singleton
from micronaut.context.annotation import Property, Requires
from micronaut.graphql.ws import GraphQLWsConnectionInterceptor
from micronaut.http import HttpStatus
from micronaut.http.exceptions import HttpStatusException
from micronaut.json import JsonMapper
from micronaut.runtime.server import EmbeddedServer
from micronaut.security.authentication import Authentication
from micronaut.test.extensions.junit5.annotation import MicronautTest
from micronaut.websocket import WebSocketClient
from org.junit.jupiter.api import Assertions, Test
from org.reactivestreams import Publisher
from reactor.core.publisher import Mono

from .GraphQLWsTestClient import GraphQLWsTestClient
from .TokenInterceptor import TokenInterceptor
from .Tokens import Tokens
from .TokenValidator import TokenValidator


@MicronautTest
@Property(name="spec.name", value="TokenInterceptorTest")
class TokenInterceptorTest:

    server: Annotated[EmbeddedServer, Inject]
    json: Annotated[JsonMapper, Inject]
    interceptor: Annotated[TokenInterceptor, Inject]

    @Test
    def test_the_user_of_the_operations_of_a_connection_is_that_of_its_token(self) -> None:
        assert "\"me\":\"alice\"" in self._operation("token-alice", "{ me }")
        assert "\"accounts\":42" in self._operation("token-root", "{ me accounts }")

    @Test
    def test_a_connection_with_an_unknown_token_is_rejected(self) -> None:
        context = GraphQLContext.newContext().build()
        # the session is None: the interceptor keeps nothing in it
        rejection = Assertions.assertThrows(
            HttpStatusException,
            lambda: Mono.from_(self.interceptor.onConnectionInit({"token": "nope"}, None, context)).block())
        Assertions.assertEquals(HttpStatus.UNAUTHORIZED, rejection.getStatus())
        Assertions.assertFalse(context.hasKey(GraphQLWsConnectionInterceptor.PRINCIPAL_CONTEXT_KEY))

    def _operation(self, token: str, query: str) -> str:
        """Returns the first message the server answers an operation with, on a new graphql-ws connection."""
        with (closing(self.server.getApplicationContext().createBean(WebSocketClient, self.server.getURI())) as client,
              closing(Mono.from_(client.connect(GraphQLWsTestClient, "/graphql-ws")).block()) as ws):
            ws.send(self.json.writeValueAsString({"type": "connection_init", "payload": {"token": token}}))
            assert "connection_ack" in ws.next()
            ws.send(self.json.writeValueAsString({"id": "1", "type": "subscribe", "payload": {"query": query}}))
            return ws.next()


@Singleton
@Requires(property="spec.name", value="TokenInterceptorTest")
class KnownTokens(TokenValidator):
    """Validates the tokens of the example."""

    def __init__(self, tokens: Tokens) -> None:
        self._tokens = tokens

    def validate(self, token: str) -> Publisher[Authentication]:
        user = self._tokens.user(token)
        return Mono.empty() if user is None else Mono.just(Authentication.build(user, self._tokens.roles(token)))
