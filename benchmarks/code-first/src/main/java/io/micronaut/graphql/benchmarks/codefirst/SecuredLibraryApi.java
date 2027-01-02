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
package io.micronaut.graphql.benchmarks.codefirst;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.NonBlocking;
import io.micronaut.core.annotation.NonNull;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.Query;
import jakarta.annotation.security.RolesAllowed;

/**
 * Secured field mirroring {@code library.graphqls} when {@code benchmark.secured=true}.
 */
@GraphQLApi
@Requires(property = Library.API_PROPERTY, value = "code-first")
@Requires(property = "benchmark.secured", value = "true")
public class SecuredLibraryApi {

    /**
     * @return a constant protected by {@link RolesAllowed}
     */
    @Query
    @NonBlocking
    @RolesAllowed("ROLE_BENCH")
    public @NonNull String securedPing() {
        return "pong";
    }
}
