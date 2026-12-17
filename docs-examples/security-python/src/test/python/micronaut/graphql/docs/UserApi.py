# tag::imports[]
from typing import Annotated

from java.security import Principal
from micronaut.graphql.annotation import ContextValue, GraphQLApi, Query
from micronaut.graphql.ws import GraphQLWsConnectionInterceptor
from micronaut.security.authentication import Authentication

from .Account import Account
from .AccountRepository import AccountRepository
from .Tokens import Tokens
# end::imports[]


@GraphQLApi
class UserApi:
    """The fields of the examples of the user of a request."""

    def __init__(self, account_repository: AccountRepository, tokens: Tokens) -> None:
        self._account_repository = account_repository
        self._tokens = tokens

    # tag::user[]
    @Query
    def account(self, authentication: Authentication) -> Account:  # <1>
        return self._account_repository.find_by_owner(authentication.getName())

    @Query
    def greeting(self, authentication: Authentication | None) -> str:  # <2>
        return "Hello" if authentication is None else f"Hello {authentication.getName()}"
    # end::user[]

    # tag::me[]
    @Query
    def me(self, payload: Annotated[dict[str, object] | None, ContextValue(GraphQLWsConnectionInterceptor.CONNECTION_INIT_PAYLOAD_CONTEXT_KEY)],
           authentication: Authentication | None) -> str | None:
        if payload is None:  # a request over HTTP
            return None if authentication is None else authentication.getName()
        # the token of the connection's connection_init message, which the client may send as any value
        token = payload.get("token")
        return self._tokens.user(token) if isinstance(token, str) else None
    # end::me[]

    @Query
    def whoami(self, principal: Principal) -> str:
        return principal.getName()
