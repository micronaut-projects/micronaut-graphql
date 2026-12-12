# tag::imports[]
from typing import Any

from jakarta.inject import Singleton
from java.lang import IllegalArgumentException
from micronaut.context.annotation import Requires
from micronaut.graphql.ws import GraphQLWsConnectionInterceptor
from micronaut.websocket import WebSocketSession
from org.reactivestreams import Publisher
from reactor.core.publisher import Mono

from .TokenValidator import TokenValidator
# end::imports[]


@Requires(property="spec.name", value="TokenInterceptorTest")
# tag::clazz[]
@Singleton
class TokenInterceptor(GraphQLWsConnectionInterceptor):

    def __init__(self, validator: TokenValidator) -> None:
        self._validator = validator

    def onConnectionInit(self, payload: dict[str, Any], session: WebSocketSession) -> Publisher[dict[str, Any]]:
        def accept(user: str) -> dict[str, Any]:
            session.put("user", user)
            return {}

        return (Mono.from_(self._validator.validate(payload.get("token")))
                .switchIfEmpty(Mono.error(IllegalArgumentException("Invalid token")))
                .map(accept))
# end::clazz[]
