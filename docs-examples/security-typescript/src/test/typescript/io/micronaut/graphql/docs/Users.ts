import { HttpRequest } from "java:io.micronaut.http";
import { AuthenticationFailureReason, AuthenticationRequest, AuthenticationResponse } from "java:io.micronaut.security.authentication";
import { HttpRequestAuthenticationProvider } from "java:io.micronaut.security.authentication.provider";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Users implements HttpRequestAuthenticationProvider.Required {
    private readonly roles = new Map([["alice", ["USER"]], ["root", ["ADMIN"]]]);

    authenticate(request: HttpRequest<any>, authenticationRequest: AuthenticationRequest<string, string>): AuthenticationResponse {
        const user = authenticationRequest.getIdentity();
        const roles = this.roles.get(user);
        return roles && authenticationRequest.getSecret() === "secret"
            ? AuthenticationResponse.success(user, roles)
            : AuthenticationResponse.failure(AuthenticationFailureReason.CREDENTIALS_DO_NOT_MATCH);
    }
}
