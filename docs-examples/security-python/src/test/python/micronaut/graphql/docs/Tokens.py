from jakarta.inject import Singleton


@Singleton
class Tokens:
    """The tokens of the example, which a graphql-ws client sends in its connection_init payload."""

    def __init__(self) -> None:
        self._roles = {"token-root": ["ADMIN"], "token-alice": ["USER"]}

    def roles(self, token: str) -> list[str] | None:
        return self._roles.get(token)
