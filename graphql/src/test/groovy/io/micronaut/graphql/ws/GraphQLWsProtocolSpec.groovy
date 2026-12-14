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
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.websocket.CloseReason
import io.micronaut.websocket.WebSocketClient
import io.micronaut.websocket.annotation.ClientWebSocket
import io.micronaut.websocket.annotation.OnClose
import io.micronaut.websocket.annotation.OnMessage
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.BlockingQueue
import java.util.concurrent.TimeUnit

class GraphQLWsProtocolSpec extends Specification {

    @AutoCleanup
    EmbeddedServer embeddedServer = ApplicationContext.run(EmbeddedServer, ["spec.name": GraphQLWsProtocolSpec.simpleName], "websocket") as EmbeddedServer

    WebSocketClient wsClient = embeddedServer.applicationContext.createBean(WebSocketClient, embeddedServer.getURI())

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

    void "a connection that did not negotiate the graphql-transport-ws subprotocol is closed with 4406"() {
        when:
        NoSubprotocolClient client = Flux.from(wsClient.connect(NoSubprotocolClient, "/graphql-ws")).blockFirst()

        then:
        eventually { client.closed }
        client.closeReason.code == 4406
        client.closeReason.reason == "Subprotocol not acceptable."
        client.messages.poll(100, TimeUnit.MILLISECONDS) == null
    }

    void "a message larger than the limit closes the connection with 1009"() {
        given:
        GraphQLWsClient client = Flux.from(wsClient.connect(GraphQLWsClient, "/graphql-ws")).blockFirst()

        when: "the client sends a message of more than 64 KiB"
        client.send(new ConnectionInitMessage([padding: "x" * 70_000]))

        then:
        client.nextResponse() == null
        eventually { client.closed }
        client.closeReason.code == CloseReason.MESSAGE_TO_BIG.code
    }

    void "a message within the limit is handled"() {
        given:
        GraphQLWsClient client = Flux.from(wsClient.connect(GraphQLWsClient, "/graphql-ws")).blockFirst()

        when:
        client.send(new ConnectionInitMessage([padding: "x" * 60_000]))

        then:
        client.nextResponse() instanceof ConnectionAckMessage
        !client.closed
    }

    @Requires(property = "spec.name", value = "GraphQLWsProtocolSpec")
    @ClientWebSocket
    static abstract class NoSubprotocolClient implements AutoCloseable {

        final BlockingQueue<String> messages = new ArrayBlockingQueue<>(10)

        volatile boolean closed

        volatile CloseReason closeReason

        @OnMessage
        void onMessage(String message) {
            messages.add(message)
        }

        @OnClose
        void onClose(CloseReason reason) {
            closeReason = reason
            closed = true
        }
    }
}
