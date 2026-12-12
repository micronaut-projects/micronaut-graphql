from jakarta.inject import Singleton


@Singleton
class AccountRepository:
    """The accounts of the example."""

    def count(self) -> int:
        return 42
