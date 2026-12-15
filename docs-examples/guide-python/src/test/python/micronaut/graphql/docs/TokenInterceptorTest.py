from typing import Annotated

from jakarta.inject import Inject, Singleton
from java.lang import IllegalArgumentException
from micronaut.context.annotation import Property, Requires
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Assertions, Test
from org.reactivestreams import Publisher
from reactor.core.publisher import Mono

from .TokenInterceptor import TokenInterceptor
from .TokenValidator import TokenValidator


@MicronautTest(startApplication=False)
@Property(name="spec.name", value="TokenInterceptorTest")
class TokenInterceptorTest:
    """Rejects the connection_init of a graphql-ws connection whose token the validator does not know."""

    interceptor: Annotated[TokenInterceptor, Inject]

    @Test
    def test_an_unknown_token_is_rejected(self) -> None:
        Assertions.assertThrows(IllegalArgumentException,
                                lambda: Mono.from_(self.interceptor.onConnectionInit({"token": "nope"}, None)).block())

    @Test
    def test_a_known_token_is_acknowledged_without_touching_the_session(self) -> None:
        # the session is None: the interceptor keeps nothing in it
        Assertions.assertEqual({}, dict(Mono.from_(self.interceptor.onConnectionInit({"token": "token-alice"}, None)).block()))


@Singleton
@Requires(property="spec.name", value="TokenInterceptorTest")
class KnownTokens(TokenValidator):

    def validate(self, token: str) -> Publisher[str]:
        return Mono.justOrEmpty("alice" if token == "token-alice" else None)
