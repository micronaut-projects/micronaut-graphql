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
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.rules.SecurityRule;
import jakarta.annotation.security.DenyAll;
import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;

/**
 * Every field needs an authenticated user, unless its method says otherwise.
 */
@GraphQLApi
@Secured(SecurityRule.IS_AUTHENTICATED)
public class AccountApi {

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

    @Mutation
    @PermitAll
    public String ping() {
        return "pong";
    }
}
