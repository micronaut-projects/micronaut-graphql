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

import graphql.GraphQLContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.util.StringUtils;
import io.micronaut.graphql.ws.GraphQLWsConnectionInterceptor;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.websocket.WebSocketSession;
import jakarta.inject.Singleton;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Mono;

import java.util.Map;

/**
 * Authenticates a graphql-ws connection by the token in the payload of its
 * {@code connection_init} message. A connection without a token is not rejected.
 */
@Singleton
@Requires(property = "example.token-user", value = StringUtils.TRUE)
class TokenInterceptor implements GraphQLWsConnectionInterceptor {

    @Override
    public Publisher<Map<String, Object>> onConnectionInit(Map<String, Object> payload, WebSocketSession session, GraphQLContext context) {
        if (payload.get("token") instanceof String token) {
            Authentication user = Users.ofToken(token);
            if (user == null) {
                return Mono.error(new HttpStatusException(HttpStatus.UNAUTHORIZED, "Invalid token"));
            }
            context.put(PRINCIPAL_CONTEXT_KEY, user);
        }
        return Mono.empty();
    }
}
