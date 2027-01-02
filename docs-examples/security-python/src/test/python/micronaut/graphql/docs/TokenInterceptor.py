# tag::imports[]
from typing import Any

from graphql import GraphQLContext
from jakarta.inject import Singleton
from micronaut.context.annotation import Requires
from micronaut.graphql.ws import GraphQLWsConnectionInterceptor
from micronaut.http import HttpStatus
from micronaut.http.exceptions import HttpStatusException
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

    def onConnectionInit(self, payload: dict[str, Any], session: WebSocketSession, context: GraphQLContext) -> Publisher[dict[str, Any]]:
        return (Mono.from_(self._validator.validate(payload.get("token")))  # <1>
                .switchIfEmpty(Mono.error(HttpStatusException(HttpStatus.UNAUTHORIZED, "Invalid token")))  # <2>
                .doOnNext(lambda authentication: context.put(GraphQLWsConnectionInterceptor.PRINCIPAL_CONTEXT_KEY, authentication))  # <3>
                .thenReturn({}))  # <4>
# end::clazz[]
