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
        GraphQLWsClient client = Flux.from(wsClient.connect(GraphQLWsClient, "/graphql-ws")).blockFirst(Duration.ofSeconds(5))
        client.send(new ConnectionInitMessage())
        assert client.nextResponse() instanceof ConnectionAckMessage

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
        [[what, query], error] << [[["interceptor", "{ intercepted }"], ["value", "{ unwritable }"], ["event", "subscription { unwritable }"], ["exception handler", "subscription { failing { value } }"]], RequestCompletionSpec.ERRORS].combinations()
    }

    void "a connection whose interceptor throws a #error.class.simpleName is closed"() {
        given:
        RequestCompletionSpec.thrown = error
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
        error << RequestCompletionSpec.ERRORS
    }

    @Singleton
    @Requires(property = "spec.failing-connection")
    static class FailingConnectionInterceptor implements GraphQLWsConnectionInterceptor {
        @Override
        Publisher<Map<String, Object>> onConnectionInit(Map<String, Object> payload, WebSocketSession session, GraphQLContext context) {
            throw RequestCompletionSpec.thrown
        }
    }
}
