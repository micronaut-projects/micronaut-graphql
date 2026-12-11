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
package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.context.annotation.Requires
import io.micronaut.graphql.ws.GraphQLWsConnectionInterceptor
import io.micronaut.websocket.WebSocketSession
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import reactor.core.publisher.Mono
// end::imports[]

@Requires(property = "spec.name", value = "TokenInterceptorTest")
// tag::clazz[]
@Singleton
class TokenInterceptor(private val validator: TokenValidator) : GraphQLWsConnectionInterceptor {

    override fun onConnectionInit(payload: Map<String, Any>, session: WebSocketSession): Publisher<Map<String, Any>> =
        Mono.from(validator.validate(payload["token"] as String))
            .switchIfEmpty(Mono.error(IllegalArgumentException("Invalid token")))
            .map { user ->
                session.put("user", user)
                emptyMap()
            }
}
// end::clazz[]
