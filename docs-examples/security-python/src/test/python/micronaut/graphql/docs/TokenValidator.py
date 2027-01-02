from abc import ABC, abstractmethod

from micronaut.security.authentication import Authentication
from org.reactivestreams import Publisher


class TokenValidator(ABC):
    """Validates the token of a graphql-ws connection, giving its user."""

    @abstractmethod
    def validate(self, token: str) -> Publisher[Authentication]:
        ...
