# tag::imports[]
from jakarta.annotation.security import RolesAllowed
from micronaut.graphql.annotation import GraphQLApi, Query
from micronaut.security.annotation import Secured
from micronaut.security.rules import SecurityRule

from .AccountRepository import AccountRepository
# end::imports[]


# tag::clazz[]
@GraphQLApi
@Secured(SecurityRule.IS_AUTHENTICATED)  # <1>
class AccountApi:

    def __init__(self, account_repository: AccountRepository) -> None:
        self._account_repository = account_repository

    @Query
    @Secured(SecurityRule.IS_ANONYMOUS)  # <2>
    def hello(self) -> str:
        return "world"

    @Query
    @RolesAllowed("ADMIN")  # <3>
    def accounts(self) -> int | None:
        return self._account_repository.count()
# end::clazz[]
