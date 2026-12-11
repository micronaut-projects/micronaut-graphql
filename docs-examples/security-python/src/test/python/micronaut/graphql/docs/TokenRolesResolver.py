# tag::imports[]
from graphql import GraphQLContext
from jakarta.inject import Singleton
from micronaut.graphql import GraphQLRequest
from micronaut.graphql.security import GraphQLRolesResolver
from micronaut.graphql.ws import GraphQLWsConnectionInterceptor
from micronaut.security.authentication import Authentication

from .Tokens import Tokens
# end::imports[]


# tag::clazz[]
@Singleton
class TokenRolesResolver(GraphQLRolesResolver):

    def __init__(self, tokens: Tokens) -> None:
        self._tokens = tokens

    def roles(self, request: GraphQLRequest, context: GraphQLContext) -> list[str] | None:
        payload = context.get(GraphQLWsConnectionInterceptor.CONNECTION_INIT_PAYLOAD_CONTEXT_KEY)
        if payload is not None and isinstance(token := payload.get("token"), str):
            return self._tokens.roles(token)  # <1>
        http_request = request.getHttpRequest()
        if http_request is None:
            return None
        return http_request.getUserPrincipal(Authentication).map(lambda authentication: authentication.getRoles()).orElse(None)
# end::clazz[]
