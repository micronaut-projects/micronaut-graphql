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
import graphql.GraphQLContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.graphql.ws.GraphQLWsConnectionInterceptor;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.websocket.WebSocketSession;
import jakarta.inject.Singleton;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Mono;

import java.util.Map;
// end::imports[]

@Requires(property = "spec.name", value = "TokenInterceptorTest")
// tag::clazz[]
@Singleton
class TokenInterceptor implements GraphQLWsConnectionInterceptor {

    private final TokenValidator validator;

    TokenInterceptor(TokenValidator validator) {
        this.validator = validator;
    }

    @Override
    public Publisher<Map<String, Object>> onConnectionInit(Map<String, Object> payload, WebSocketSession session, GraphQLContext context) {
        return Mono.from(validator.validate((String) payload.get("token"))) // <1>
                .switchIfEmpty(Mono.error(new HttpStatusException(HttpStatus.UNAUTHORIZED, "Invalid token"))) // <2>
                .doOnNext(authentication -> context.put(PRINCIPAL_CONTEXT_KEY, authentication)) // <3>
                .thenReturn(Map.of()); // <4>
    }
}
// end::clazz[]
