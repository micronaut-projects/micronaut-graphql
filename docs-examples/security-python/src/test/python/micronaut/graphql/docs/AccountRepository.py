from jakarta.inject import Singleton

from .Account import Account


@Singleton
class AccountRepository:
    """The accounts of the example."""

    def count(self) -> int:
        return 42

    def find_by_owner(self, owner: str) -> Account:
        return Account(owner, 100)
