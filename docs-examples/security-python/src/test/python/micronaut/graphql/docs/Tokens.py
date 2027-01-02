from jakarta.inject import Singleton


@Singleton
class Tokens:
    """The tokens of the example, which a graphql-ws client sends in its connection_init payload."""

    def __init__(self) -> None:
        self._roles = {"token-root": ["ADMIN"], "token-alice": ["USER"]}
        self._users = {"token-root": "root", "token-alice": "alice"}

    def roles(self, token: str) -> list[str] | None:
        return self._roles.get(token)

    def user(self, token: str | None) -> str | None:
        """Returns the name of the user whose token it is, if any."""
        return self._users.get(token)
