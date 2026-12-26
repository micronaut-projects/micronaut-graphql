/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package example.security;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpRequest;
import io.micronaut.security.rules.SecurityRule;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.authentication.AuthenticationFailureReason;
import io.micronaut.security.authentication.AuthenticationRequest;
import io.micronaut.security.authentication.AuthenticationResponse;
import io.micronaut.security.authentication.provider.HttpRequestAuthenticationProvider;
import jakarta.inject.Singleton;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Two users, for the example: alice, a user, and root, an administrator.
 */
@Singleton
class Users<B> implements HttpRequestAuthenticationProvider<B> {

    private static final String TOKEN_PREFIX = "token-";

    private static final Map<String, List<String>> ROLES = new ConcurrentHashMap<>(Map.of("alice", List.of("USER"),
            "root", List.of("ADMIN"), "odd", List.of(SecurityRule.DENY_ALL)));

    /**
     * Gives a user other roles, as an administrator might while the user is connected.
     *
     * @param user  the name of the user
     * @param roles the roles the user now has
     */
    static void grant(String user, List<String> roles) {
        ROLES.put(user, List.copyOf(roles));
    }

    /**
     * @param token the token of a user, which, for the example, is "token-" and the user's name
     * @return the roles of the user, or {@code null} if there is none
     */
    static @Nullable List<String> rolesOfToken(String token) {
        return token.startsWith(TOKEN_PREFIX) ? ROLES.get(token.substring(TOKEN_PREFIX.length())) : null;
    }

    /**
     * @param token the token of a user
     * @return the user, or {@code null} if there is none
     */
    static @Nullable Authentication ofToken(String token) {
        List<String> roles = rolesOfToken(token);
        return roles == null ? null : Authentication.build(token.substring(TOKEN_PREFIX.length()), roles);
    }

    @Override
    public AuthenticationResponse authenticate(HttpRequest<B> request, AuthenticationRequest<String, String> authenticationRequest) {
        String user = authenticationRequest.getIdentity();
        if (ROLES.containsKey(user) && "secret".equals(authenticationRequest.getSecret())) {
            return AuthenticationResponse.success(user, ROLES.get(user));
        }
        return AuthenticationResponse.failure(AuthenticationFailureReason.CREDENTIALS_DO_NOT_MATCH);
    }
}
