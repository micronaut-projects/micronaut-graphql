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

import graphql.GraphQLContext
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.graphql.RequestCompletionSpec
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.websocket.WebSocketClient
import io.micronaut.websocket.WebSocketSession
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * An operation ends, and its id can be used again, whatever the application throws while it runs.
 */
class GraphQLWsRequestCompletionSpec extends Specification {

    @Shared
    @AutoCleanup
    EmbeddedServer embeddedServer = ApplicationContext.run(EmbeddedServer, [
            "spec.name"                 : GraphQLWsRequestCompletionSpec.simpleName,
            "spec.failing"              : true,
            "graphql.graphql-ws.enabled": true,
    ])

    @Shared
    @AutoCleanup
    WebSocketClient wsClient = embeddedServer.applicationContext.createBean(WebSocketClient, embeddedServer.URI)

    void "a graphql-ws operation whose #what throws a #error.class.simpleName ends with an error message"() {
        given:
        RequestCompletionSpec.thrown = error
        GraphQLWsClient client = connect()

        when:
        client.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload(query)))
        Message message = client.nextResponse()

        then:
        message instanceof ErrorMessage
        ((ErrorMessage) message).payload == [[message: "Internal server error"]]

        when: "the id of the operation that ended is used again"
        client.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload("{ hello }")))

        then:
        client.nextResponse() instanceof NextMessage
        client.nextResponse() instanceof CompleteMessage

        cleanup:
        client?.close()

        where:
        [[what, query], error] << [[["interceptor", "{ intercepted }"], ["value", "{ unwritable }"], ["event", "subscription { unwritable }"], ["exception handler", "subscription { failing { value } }"]] + RequestCompletionSpec.SOURCES, RequestCompletionSpec.ERRORS].combinations()
    }

    void "a client completes an operation though cancelling its source throws a #error.class.simpleName"() {
        given:
        RequestCompletionSpec.thrown = error
        GraphQLWsClient client = connect()
        client.send(subscribe("1", "subscription { quiet }"))

        when:
        client.send(new CompleteMessage("1"))
        client.send(subscribe("1", "{ hello }"))

        then:
        client.nextResponse() instanceof NextMessage
        client.nextResponse() instanceof CompleteMessage

        cleanup:
        client?.close()

        where:
        error << RequestCompletionSpec.ERRORS
    }

    void "closing a connection cancels every operation though cancelling the source of others throws a #error.class.simpleName"() {
        given:
        RequestCompletionSpec.thrown = error
        RequestCompletionSpec.cancelled = new CountDownLatch(1)
        GraphQLWsClient client = connect()
        client.send(subscribe("1", "subscription { quiet }"))
        client.send(subscribe("2", "subscription { observed }"))
        client.send(subscribe("3", "subscription { quiet }"))
        client.send(subscribe("4", "{ hello }"))
        assert client.nextResponse() instanceof NextMessage

        when:
        client.close()

        then:
        RequestCompletionSpec.cancelled.await(3, TimeUnit.SECONDS)

        where:
        error << RequestCompletionSpec.ERRORS
    }

    void "a connection whose interceptor throws a #error.class.simpleName #moment is closed"() {
        given:
        RequestCompletionSpec.thrown = error
        FailingConnectionInterceptor.later = later
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
                "spec.name"                 : GraphQLWsRequestCompletionSpec.simpleName,
                "spec.failing"              : true,
                "spec.failing-connection"   : true,
                "graphql.graphql-ws.enabled": true,
        ])
        WebSocketClient connections = server.applicationContext.createBean(WebSocketClient, server.URI)
        GraphQLWsClient client = Flux.from(connections.connect(GraphQLWsClient, "/graphql-ws")).blockFirst(Duration.ofSeconds(5))

        when:
        client.send(new ConnectionInitMessage())

        then:
        client.nextResponse() == null
        client.closed
        client.closeReason.code == 4403

        cleanup:
        client?.close()
        connections?.close()
        server?.close()

        where:
        [[moment, later], error] << [[["as it is called", false], ["as what it returned is subscribed to", true]], RequestCompletionSpec.ERRORS].combinations()
    }

    private GraphQLWsClient connect() {
        GraphQLWsClient client = Flux.from(wsClient.connect(GraphQLWsClient, "/graphql-ws")).blockFirst(Duration.ofSeconds(5))
        client.send(new ConnectionInitMessage())
        assert client.nextResponse() instanceof ConnectionAckMessage
        return client
    }

    private static SubscribeMessage subscribe(String id, String document) {
        new SubscribeMessage(id, new SubscribeMessage.SubscribePayload(document))
    }

    @Singleton
    @Requires(property = "spec.failing-connection")
    static class FailingConnectionInterceptor implements GraphQLWsConnectionInterceptor {
        static volatile boolean later

        @Override
        Publisher<Map<String, Object>> onConnectionInit(Map<String, Object> payload, WebSocketSession session, GraphQLContext context) {
            if (later) {
                return { throw RequestCompletionSpec.thrown } as Publisher<Map<String, Object>>
            }
            throw RequestCompletionSpec.thrown
        }
    }
}
