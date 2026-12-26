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
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.Mutation;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.http.HttpRequest;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.rules.SecurityRule;
import jakarta.annotation.security.DenyAll;
import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;

import java.security.Principal;
import java.util.Optional;

/**
 * Every field needs an authenticated user, unless its method says otherwise.
 */
@GraphQLApi
@Secured(SecurityRule.IS_AUTHENTICATED)
public class AccountApi {

    private static final String ANONYMOUS = "anonymous";

    @Query
    @Secured(SecurityRule.IS_ANONYMOUS)
    public String hello() {
        return "world";
    }

    @Query
    public @Nullable String me(HttpRequest<?> request) {
        return request.getUserPrincipal().map(principal -> principal.getName()).orElse(null);
    }

    @Query
    @RolesAllowed("ADMIN")
    public @Nullable Integer accounts() {
        return 42;
    }

    @Query
    @Secured({"ADMIN", "AUDITOR"})
    public @Nullable String audit() {
        return "clean";
    }

    @Query
    @DenyAll
    public @Nullable String nobody() {
        return "never";
    }

    @Query
    @AdminOnly
    public @Nullable String report() {
        return "quarterly";
    }

    @Query
    @Secured({"ADMIN", "ADMIN", SecurityRule.IS_AUTHENTICATED, SecurityRule.IS_AUTHENTICATED})
    public @Nullable String repeated() {
        return "once";
    }

    @Query
    @RolesAllowed({"ADMIN", "ADMIN"})
    public @Nullable String repeatedRole() {
        return "once";
    }

    @Query
    @Secured({SecurityRule.DENY_ALL, SecurityRule.IS_ANONYMOUS, "ADMIN"})
    public @Nullable String denied() {
        return "never";
    }

    @Query
    @RolesAllowed(SecurityRule.IS_ANONYMOUS)
    public @Nullable String literalRole() {
        return "only for a role named isAnonymous()";
    }

    @Query
    @RolesAllowed(SecurityRule.DENY_ALL)
    public @Nullable String oddRole() {
        return "for a role named denyAll()";
    }

    @Query
    @Secured(SecurityRule.IS_ANONYMOUS)
    public Account account() {
        return new Account("alice", 100);
    }

    @Query
    @Secured(SecurityRule.IS_ANONYMOUS)
    public Profile profile() {
        return new Profile("alice", "alice@example.com");
    }

    @Query
    @Secured(SecurityRule.IS_ANONYMOUS)
    public @Nullable String whoami(Authentication authentication) {
        return authentication.getName();
    }

    @Query
    @Secured(SecurityRule.IS_ANONYMOUS)
    public String maybe(@Nullable Authentication authentication) {
        return authentication == null ? ANONYMOUS : authentication.getName();
    }

    @Query
    @Secured(SecurityRule.IS_ANONYMOUS)
    public String optional(Optional<Authentication> authentication) {
        return authentication.map(Authentication::getName).orElse(ANONYMOUS);
    }

    @Query
    @Secured(SecurityRule.IS_ANONYMOUS)
    public String principal(@Nullable Principal principal) {
        return principal == null ? ANONYMOUS : principal.getName();
    }

    @Mutation
    @PermitAll
    public String ping() {
        return "pong";
    }
}
