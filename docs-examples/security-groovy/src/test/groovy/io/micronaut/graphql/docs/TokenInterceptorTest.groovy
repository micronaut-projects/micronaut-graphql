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

import graphql.GraphQLContext
import io.micronaut.context.annotation.Property
import io.micronaut.context.annotation.Requires
import io.micronaut.graphql.ws.GraphQLWsConnectionInterceptor
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.json.JsonMapper
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.security.authentication.Authentication
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import io.micronaut.websocket.WebSocketClient
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import reactor.core.publisher.Mono
import spock.lang.Specification

@MicronautTest
@Property(name = "spec.name", value = "TokenInterceptorTest")
class TokenInterceptorTest extends Specification {

    @Inject
    EmbeddedServer server

    @Inject
    JsonMapper json

    @Inject
    TokenInterceptor interceptor

    void "the user of the operations of a connection is that of its token"() {
        expect:
        operation("token-alice", "{ me }").contains('"me":"alice"')
        operation("token-root", "{ me accounts }").contains('"accounts":42')
    }

    void "a connection with an unknown token is rejected"() {
        given:
        def context = GraphQLContext.newContext().build()

        when: "the session is null: the interceptor keeps nothing in it"
        Mono.from(interceptor.onConnectionInit([token: "nope"], null, context)).block()

        then:
        def e = thrown(HttpStatusException)
        e.status == HttpStatus.UNAUTHORIZED
        !context.hasKey(GraphQLWsConnectionInterceptor.PRINCIPAL_CONTEXT_KEY)
    }

    /**
     * @return the first message the server answers an operation with, on a new graphql-ws connection
     */
    private String operation(String token, String query) {
        server.applicationContext.createBean(WebSocketClient, server.URI).withCloseable { WebSocketClient client ->
            Mono.from(client.connect(GraphQLWsTestClient, "/graphql-ws")).block().withCloseable { GraphQLWsTestClient ws ->
                ws.send(json.writeValueAsString([type: "connection_init", payload: [token: token]]))
                assert ws.next().contains("connection_ack")
                ws.send(json.writeValueAsString([id: "1", type: "subscribe", payload: [query: query]]))
                ws.next()
            }
        }
    }
}

/**
 * Validates the tokens of the example.
 */
@Singleton
@Requires(property = "spec.name", value = "TokenInterceptorTest")
class KnownTokens implements TokenValidator {

    private final Tokens tokens

    KnownTokens(Tokens tokens) {
        this.tokens = tokens
    }

    @Override
    Publisher<Authentication> validate(String token) {
        Mono.justOrEmpty(tokens.user(token)).map { Authentication.build(it, tokens.roles(token)) }
    }
}
