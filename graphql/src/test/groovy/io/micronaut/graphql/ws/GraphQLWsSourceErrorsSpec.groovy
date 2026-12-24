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
import io.micronaut.graphql.SourceErrorsFixture
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.websocket.WebSocketClient
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Specification

class GraphQLWsSourceErrorsSpec extends Specification {

    @AutoCleanup
    EmbeddedServer embeddedServer = ApplicationContext.run(EmbeddedServer, [
            "spec.name": "GraphQLWsSourceErrorsSpec",
            "spec.source-errors": true,
            "graphql.graphql-ws.enabled": true,
            "graphql.execution.errors.show-messages-for": [SourceErrorsFixture.ShownException.name]])

    void "the #field failure of a source ends the operation with the error of the field"() {
        given:
        GraphQLWsClient client = Flux.from(embeddedServer.applicationContext.createBean(WebSocketClient, embeddedServer.URI)
                .connect(GraphQLWsClient, "/graphql-ws")).blockFirst()
        client.send(new ConnectionInitMessage())
        assert client.nextResponse() instanceof ConnectionAckMessage

        when:
        client.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload("subscription { alias: $field }")))
        List<Message> messages = (0..before).collect { client.nextResponse() }

        then:
        messages.take(before).every { it instanceof NextMessage }
        messages.last() instanceof ErrorMessage
        Map error = ((ErrorMessage) messages.last()).payload[0]
        error.message == message
        error.path == ["alias"]
        error.locations == [[line: 1, column: 16]]
        error.extensions.classification == classification
        (error.extensions.errorId != null) == (classification == "INTERNAL_ERROR")
        !error.toString().contains("internal detail")

        and: "no complete message follows an error message"
        client.nextResponse() == null

        cleanup:
        client.close()

        where:
        field     | before | message                 | classification
        "handled" | 1      | "Handled handled"       | "DataFetchingException"
        "shown"   | 0      | "Shown to the client"   | "DataFetchingException"
        "masked"  | 0      | "Internal server error" | "INTERNAL_ERROR"
    }

    void "a failure that a handler reports no error for completes the operation"() {
        given:
        GraphQLWsClient client = Flux.from(embeddedServer.applicationContext.createBean(WebSocketClient, embeddedServer.URI)
                .connect(GraphQLWsClient, "/graphql-ws")).blockFirst()
        client.send(new ConnectionInitMessage())
        assert client.nextResponse() instanceof ConnectionAckMessage

        when:
        client.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload("subscription { silent }")))

        then:
        client.nextResponse() instanceof CompleteMessage
        client.nextResponse() == null

        cleanup:
        client.close()
    }
}
