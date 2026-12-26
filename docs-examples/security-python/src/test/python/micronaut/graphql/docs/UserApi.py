# tag::imports[]
from java.security import Principal
from micronaut.graphql.annotation import GraphQLApi, Query
from micronaut.security.authentication import Authentication

from .Account import Account
from .AccountRepository import AccountRepository
# end::imports[]


@GraphQLApi
class UserApi:
    """The fields of the examples of the user of a request."""

    def __init__(self, account_repository: AccountRepository) -> None:
        self._account_repository = account_repository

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
    def me(self, authentication: Authentication) -> str:  # over graphql-ws, the user of the token that TokenInterceptor validated
        return authentication.getName()
    # end::me[]

    @Query
    def whoami(self, principal: Principal) -> str:
        return principal.getName()
