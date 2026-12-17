from jakarta.inject import Singleton
from micronaut.http import HttpRequest
from micronaut.security.authentication import AuthenticationFailureReason, AuthenticationRequest, AuthenticationResponse
from micronaut.security.authentication.provider import HttpRequestAuthenticationProvider


@Singleton
class Users(HttpRequestAuthenticationProvider):
    """Two users, for the example: alice, a user, and root, an administrator."""

    def __init__(self) -> None:
        self._roles = {"alice": ["USER"], "root": ["ADMIN"]}

    def authenticate(self, request: HttpRequest, authentication_request: AuthenticationRequest) -> AuthenticationResponse:
        user = authentication_request.getIdentity()
        if user in self._roles and authentication_request.getSecret() == "secret":
            return AuthenticationResponse.success(user, self._roles[user])
        return AuthenticationResponse.failure(AuthenticationFailureReason.CREDENTIALS_DO_NOT_MATCH)
