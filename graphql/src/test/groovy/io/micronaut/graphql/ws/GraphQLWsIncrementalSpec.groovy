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
import io.micronaut.graphql.IncrementalDeliveryFactory
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.websocket.WebSocketClient
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.util.concurrent.CountDownLatch

class GraphQLWsIncrementalSpec extends Specification {

    static final String DEFERRED = '{ book(id: "1") { title ... @defer(label: "later") { slow author { name } } } }'

    @AutoCleanup
    EmbeddedServer embeddedServer

    @AutoCleanup
    GraphQLWsClient client

    IncrementalDeliveryFactory.IncrementalState state

    def setup() {
        embeddedServer = ApplicationContext.run(EmbeddedServer, [
                "spec.name"                            : GraphQLWsIncrementalSpec.simpleName,
                "spec.incremental"                     : "true",
                "graphql.graphql-ws.enabled"           : true,
                "graphql.execution.incremental.enabled": true,
        ])
        state = embeddedServer.applicationContext.getBean(IncrementalDeliveryFactory.IncrementalState)
        WebSocketClient wsClient = embeddedServer.applicationContext.createBean(WebSocketClient, embeddedServer.URI)
        client = Flux.from(wsClient.connect(GraphQLWsClient, "/graphql-ws")).blockFirst()
        client.send(new ConnectionInitMessage())
        assert client.nextResponse() instanceof ConnectionAckMessage
    }

    void "each payload of an operation that defers a fragment is a next message, then complete ends it"() {
        when:
        client.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload(DEFERRED)))
        Message initial = client.nextResponse()
        Message incremental = client.nextResponse()
        Message complete = client.nextResponse()

        then:
        initial instanceof NextMessage
        ((NextMessage) initial).id == "1"
        ((NextMessage) initial).payload == [data: [book: [title: "Title 1"]], hasNext: true]
        incremental instanceof NextMessage
        ((NextMessage) incremental).payload == [incremental: [[path: ["book"], label: "later", data: [slow: "slow 1", author: [name: "Author a1"]]]], hasNext: false]
        complete instanceof CompleteMessage
        ((CompleteMessage) complete).id == "1"
        eventually { state.registries[0].closed }
    }

    void "the errors of a deferred fragment are masked in its payload"() {
        when:
        client.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload('{ book(id: "1") { title ... @defer { failing } } }')))
        client.nextResponse()
        NextMessage incremental = client.nextResponse() as NextMessage

        then:
        incremental.payload.incremental[0].errors*.message == ["Internal server error"]
        client.nextResponse() instanceof CompleteMessage
    }

    void "a complete message from the client cancels the deferred fragments and releases the registry"() {
        given:
        state.release = new CountDownLatch(1)

        when:
        client.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload(DEFERRED)))
        Message initial = client.nextResponse()

        then:
        initial instanceof NextMessage
        eventually { state.slowCalls.get() == 1 }
        !state.registries[0].closed

        when:
        client.send(new CompleteMessage("1"))

        then:
        eventually { state.registries[0].closed }
        eventually { state.inputs.last().cancelled }
        client.nextResponse() == null

        cleanup:
        state?.release?.countDown()
    }

    private static boolean eventually(Closure<Boolean> condition) {
        long deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) {
                return true
            }
            Thread.sleep(20)
        }
        return condition()
    }
}
