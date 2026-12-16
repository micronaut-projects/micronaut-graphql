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

import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * The tokens of the example, which a graphql-ws client sends in its connection_init payload.
 */
@Singleton
public class Tokens {

    private final Map<String, List<String>> roles = Map.of("token-root", List.of("ADMIN"), "token-alice", List.of("USER"));
    private final Map<String, String> users = Map.of("token-root", "root", "token-alice", "alice");

    public @Nullable Collection<String> roles(String token) {
        return roles.get(token);
    }

    /**
     * @param token a token, if any
     * @return the name of the user whose token it is, if any
     */
    public @Nullable String user(@Nullable String token) {
        return token == null ? null : users.get(token);
    }
}
