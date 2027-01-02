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
package io.micronaut.graphql.ws

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.convert.value.MutableConvertibleValuesMap
import io.micronaut.http.HttpRequest
import io.micronaut.http.annotation.RequestFilter
import io.micronaut.http.annotation.ServerFilter
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.websocket.WebSocketClient
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Specification

/**
 * The attributes of a WebSocket session are those of the HTTP session when Micronaut Session is
 * used: its filter puts the session in the {@code micronaut.SESSION} attribute of the upgrade
 * request. Two connections of a browser then share them, as two tabs with one session cookie do.
 */
class GraphQLWsSharedSessionSpec extends Specification {

    static final MutableConvertibleValuesMap<Object> HTTP_SESSION = new MutableConvertibleValuesMap<>()

    @AutoCleanup
    EmbeddedServer embeddedServer = ApplicationContext.run(EmbeddedServer, ["spec.name": GraphQLWsSharedSessionSpec.simpleName], "websocket") as EmbeddedServer

    WebSocketClient wsClient = embeddedServer.applicationContext.createBean(WebSocketClient, embeddedServer.getURI())

    private GraphQLWsClient connect() {
        return Flux.from(wsClient.connect(GraphQLWsClient, "/graphql-ws")).blockFirst()
    }

    private static boolean eventually(Closure<Boolean> condition) {
        long deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) {
                return true
            }
            Thread.sleep(25)
        }
        return condition()
    }

    void "connections whose sessions share their attributes keep their own graphql-ws state"() {
        given: "two connections of one HTTP session"
        HTTP_SESSION.clear()
        GraphQLWsClient first = connect()
        GraphQLWsClient second = connect()

        when: "both initialise"
        first.send(new ConnectionInitMessage())
        second.send(new ConnectionInitMessage())

        then: "each is acknowledged, neither is closed as initialised twice"
        first.nextResponse() instanceof ConnectionAckMessage
        second.nextResponse() instanceof ConnectionAckMessage
        !first.closed
        !second.closed

        when: "the second subscribes with the id the first uses, and the first closes"
        first.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload("subscription { counter }")))
        second.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload("subscription { counter }")))
        assert first.nextResponse() instanceof NextMessage
        assert second.nextResponse() instanceof NextMessage
        first.close()

        then: "the operation of the second runs to its end"
        eventually { first.closed }
        second.nextResponse() instanceof NextMessage
        second.nextResponse() instanceof NextMessage
        second.nextResponse() instanceof CompleteMessage
        !second.closed

        cleanup:
        second?.close()
    }

    @Requires(property = "spec.name", value = "GraphQLWsSharedSessionSpec")
    @ServerFilter("/graphql-ws")
    static class SharedSessionFilter {

        @RequestFilter
        void share(HttpRequest<?> request) {
            // what the filter of Micronaut Session does with the session of the request's cookie
            request.setAttribute("micronaut.SESSION", HTTP_SESSION)
        }
    }
}
