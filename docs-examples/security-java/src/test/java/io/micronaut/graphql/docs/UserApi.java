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
package io.micronaut.graphql.docs;

// tag::imports[]
import io.micronaut.graphql.annotation.ContextValue;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.graphql.ws.GraphQLWsConnectionInterceptor;
import io.micronaut.security.authentication.Authentication;
import org.jspecify.annotations.Nullable;

import java.security.Principal;
import java.util.Map;
// end::imports[]

/**
 * The fields of the examples of the user of a request.
 */
@GraphQLApi
public class UserApi {

    private final AccountRepository accountRepository;
    private final Tokens tokens;

    public UserApi(AccountRepository accountRepository, Tokens tokens) {
        this.accountRepository = accountRepository;
        this.tokens = tokens;
    }

    // tag::user[]
    @Query
    public Account account(Authentication authentication) { // <1>
        return accountRepository.findByOwner(authentication.getName());
    }

    @Query
    public String greeting(@Nullable Authentication authentication) { // <2>
        return authentication == null ? "Hello" : "Hello " + authentication.getName();
    }
    // end::user[]

    // tag::me[]
    @Query
    public @Nullable String me(@Nullable @ContextValue(GraphQLWsConnectionInterceptor.CONNECTION_INIT_PAYLOAD_CONTEXT_KEY) Map<String, Object> payload,
                               @Nullable Authentication authentication) {
        if (payload == null) { // a request over HTTP
            return authentication == null ? null : authentication.getName();
        }
        // the token of the connection's connection_init message, which the client may send as any value
        return payload.get("token") instanceof String token ? tokens.user(token) : null;
    }
    // end::me[]

    @Query
    public String whoami(Principal principal) {
        return principal.getName();
    }
}
