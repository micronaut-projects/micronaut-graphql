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

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import graphql.ExecutionResult
import graphql.GraphQLContext
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Value
import io.micronaut.graphql.GraphQLInterceptor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import org.slf4j.LoggerFactory
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.atomic.AtomicBoolean
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.websocket.WebSocketClient
import io.micronaut.websocket.WebSocketSession
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono

import java.time.Duration
import spock.lang.AutoCleanup
import spock.lang.Specification

class GraphQLWsConnectionSpec extends Specification {

    @AutoCleanup
    EmbeddedServer embeddedServer

    WebSocketClient wsClient

    private GraphQLWsClient start(Map<String, Object> properties) {
        embeddedServer = ApplicationContext.run(EmbeddedServer, ["spec.name": GraphQLWsConnectionSpec.simpleName] + properties, "websocket") as EmbeddedServer
        wsClient = embeddedServer.applicationContext.createBean(WebSocketClient, embeddedServer.getURI())
        return Flux.from(wsClient.connect(GraphQLWsClient, embeddedServer.applicationContext.getProperty("graphql.graphql-ws.path", String).orElse("/graphql-ws"))).blockFirst()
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

    void "an interceptor sees the init payload, answers with the ack payload, and operations see both"() {
        given:
        GraphQLWsClient client = start(["spec.interceptor": "accept"])

        when:
        client.send(new ConnectionInitMessage([token: "secret"]))
        Message ack = client.nextResponse()

        then:
        ack instanceof ConnectionAckMessage
        ((ConnectionAckMessage) ack).payload == [user: "alice"]

        when:
        client.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload("{ connection }")))
        Message next = client.nextResponse()

        then:
        next instanceof NextMessage
        ((NextMessage) next).payload == [data: [connection: "secret/alice"]]
    }

    void "what an interceptor puts in the context of a connection is seen by the operations of that connection only"() {
        given: "two connections that are open at once"
        GraphQLWsClient first = start(["spec.interceptor": "token"])
        GraphQLWsClient second = Flux.from(wsClient.connect(GraphQLWsClient, "/graphql-ws")).blockFirst()
        first.send(new ConnectionInitMessage([token: "one"]))
        assert first.nextResponse() instanceof ConnectionAckMessage

        when: "the second has not initialised with a token"
        second.send(new ConnectionInitMessage())
        assert second.nextResponse() instanceof ConnectionAckMessage

        then:
        connection(second, "1") == "null/null"
        connection(first, "1") == "one/user of one"
        connection(first, "2") == "one/user of one"
        connection(second, "2") == "null/null"

        cleanup:
        second?.close()
    }

    private static String connection(GraphQLWsClient client, String id) {
        client.send(new SubscribeMessage(id, new SubscribeMessage.SubscribePayload("{ connection }")))
        NextMessage next = client.nextResponse() as NextMessage
        assert client.nextResponse() instanceof CompleteMessage
        return next.payload.data.connection
    }

    void "a subscribe message sent while an interceptor runs waits for the acknowledgement"() {
        given:
        GraphQLWsClient client = start(["spec.interceptor": "slow"])

        when: "the client subscribes without waiting for the acknowledgement"
        client.send(new ConnectionInitMessage([token: "secret"]))
        client.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload("{ connection }")))
        Message ack = client.nextResponse()
        Message next = client.nextResponse()

        then: "the operation runs after the acknowledgement, and the connection stays open"
        ack instanceof ConnectionAckMessage
        next instanceof NextMessage
        ((NextMessage) next).payload == [data: [connection: "secret/alice"]]
        !client.closed
    }

    void "an interceptor that fails rejects the connection with 4403"() {
        given:
        GraphQLWsClient client = start(["spec.interceptor": "reject"])

        when:
        client.send(new ConnectionInitMessage([token: "wrong"]))

        then:
        client.nextResponse() == null
        eventually { client.closed }
        client.closeReason.code == 4403
        client.closeReason.reason == "Forbidden."
    }

    void "an interceptor that rejects the connection with HTTP status #status closes it with #code"() {
        given:
        GraphQLWsClient client = start(["spec.interceptor": "status", "spec.status": status, "spec.message": message])

        when:
        client.send(new ConnectionInitMessage([token: "wrong"]))

        then:
        client.nextResponse() == null
        eventually { client.closed }
        client.closeReason.code == code
        client.closeReason.reason == reason

        where:
        status | message         || code | reason
        401    | "Invalid token" || 4401 | "Invalid token"
        403    | "Not a member"  || 4403 | "Not a member"
        429    | ""              || 4429 | "Too Many Requests."
        503    | "Try later"     || 4500 | "Try later"
    }

    void "the connection initialisation timeout closes a connection whose interceptor does not finish"() {
        given:
        HangingInterceptor.CANCELLED.set(false)
        GraphQLWsClient client = start(["spec.interceptor": "hang", "graphql.graphql-ws.connection-init-wait-timeout": "500ms"])

        when:
        client.send(new ConnectionInitMessage())

        then: "the connection is closed as one that did not initialise in time"
        client.nextResponse() == null
        eventually { client.closed }
        client.closeReason.code == 4408
        client.closeReason.reason == "Connection initialisation timeout."

        and: "the interceptor is cancelled"
        eventually { HangingInterceptor.CANCELLED.get() }
    }

    void "an operation that an interceptor refuses with an HTTP status tells the client why, without logging an error"() {
        given:
        Logger handlerLog = (Logger) LoggerFactory.getLogger(GraphQLWsHandler)
        ListAppender<ILoggingEvent> logged = new ListAppender<>()
        logged.start()
        handlerLog.addAppender(logged)
        GraphQLWsClient client = start(["spec.interceptor": "refuse-operation"])
        client.send(new ConnectionInitMessage())
        assert client.nextResponse() instanceof ConnectionAckMessage

        when:
        client.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload("{ foo }")))
        Message response = client.nextResponse()

        then: "the message of the refusal, as over HTTP"
        response instanceof ErrorMessage
        response.id == "1"
        ((ErrorMessage) response).payload == [[message: "Not for you"]]
        !client.closed

        and: "a refusal is not an error of the server"
        !new ArrayList<>(logged.list).any { it.level == Level.ERROR }

        cleanup:
        handlerLog.detachAppender(logged)
    }

    void "an operation that an interceptor refuses with an HTTP status and #description tells the client what HTTP would"() {
        given:
        GraphQLWsClient client = start(["spec.interceptor": "refuse-with-body", "spec.body": body ?: ""])
        client.send(new ConnectionInitMessage())
        assert client.nextResponse() instanceof ConnectionAckMessage

        when:
        client.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload("{ foo }")))
        Message response = client.nextResponse()

        then:
        response instanceof ErrorMessage
        ((ErrorMessage) response).payload == [[message: message]]

        where:
        description             | body                  | message
        "a text body"           | "Refused by the body" | "Refused by the body"
        "neither body nor text" | null                  | "Forbidden"
    }

    void "a subscription whose events fail with an HTTP status tells the client the default message, and logs the failure"() {
        given:
        Logger handlerLog = (Logger) LoggerFactory.getLogger("io.micronaut.graphql.GraphQLErrorMapper")
        ListAppender<ILoggingEvent> logged = new ListAppender<>()
        logged.start()
        handlerLog.addAppender(logged)
        GraphQLWsClient client = start([:])
        client.send(new ConnectionInitMessage())
        assert client.nextResponse() instanceof ConnectionAckMessage

        when:
        client.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload("subscription { failing }")))
        Message first = client.nextResponse()
        Message second = client.nextResponse()

        then: "the event before the failure is delivered"
        first instanceof NextMessage

        and: "the failure is no refusal: the client is told the default message, not that of the exception"
        second instanceof ErrorMessage
        second.id == "1"
        ((ErrorMessage) second).payload*.message == ["Internal server error"]
        eventually { new ArrayList<>(logged.list).any { it.level == Level.ERROR } }

        cleanup:
        handlerLog.detachAppender(logged)
    }

    void "a mutation is refused when mutations are disabled, and queries still run"() {
        given:
        GraphQLWsClient client = start(["graphql.graphql-ws.mutations-enabled": false])
        client.send(new ConnectionInitMessage())
        assert client.nextResponse() instanceof ConnectionAckMessage

        when:
        client.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload('mutation { change(newValue: "B") { current } }')))
        Message refused = client.nextResponse()
        client.send(new SubscribeMessage("2", new SubscribeMessage.SubscribePayload("{ foo }")))
        Message next = client.nextResponse()

        then:
        refused instanceof ErrorMessage
        refused.id == "1"
        ((ErrorMessage) refused).payload[0].message == "This request cannot execute a mutation operation"
        next instanceof NextMessage
        ((NextMessage) next).payload == [data: [foo: "bar"]]
        !client.closed
    }

    void "a mutation runs by default"() {
        given:
        GraphQLWsClient client = start([:])
        client.send(new ConnectionInitMessage())
        assert client.nextResponse() instanceof ConnectionAckMessage

        when:
        client.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload('mutation { change(newValue: "B") { current } }')))
        Message next = client.nextResponse()

        then:
        next instanceof NextMessage
        ((NextMessage) next).payload == [data: [change: [current: "B"]]]
    }

    void "the server pings an acknowledged connection to keep it alive"() {
        given:
        GraphQLWsClient client = start(["graphql.graphql-ws.keep-alive": "100ms"])

        when:
        client.send(new ConnectionInitMessage())

        then:
        client.nextResponse() instanceof ConnectionAckMessage
        client.nextResponse() instanceof PingMessage
    }

    void "the server closes a connection whose client sends nothing for its read idle timeout"() {
        given:
        GraphQLWsClient client = start(["micronaut.server.read-idle-timeout": "1s", "graphql.graphql-ws.keep-alive": "0s"])
        client.send(new ConnectionInitMessage())
        assert client.nextResponse() instanceof ConnectionAckMessage

        when: "the client only receives the events of a subscription"
        client.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload("subscription { counter }")))

        then:
        eventually { client.closed }
        client.closeReason.code == 1001
    }

    void "the answers to the pings of the server keep a connection whose client sends nothing else open"() {
        given:
        GraphQLWsClient client = start(["micronaut.server.read-idle-timeout": "2s", "graphql.graphql-ws.keep-alive": "300ms"])
        client.send(new ConnectionInitMessage())
        assert client.nextResponse() instanceof ConnectionAckMessage

        when: "the client receives the events of a subscription that runs for about three seconds"
        client.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload("subscription { counter }")))
        List<Message> messages = []
        Message message
        while ((message = client.nextResponse()) != null) {
            if (message instanceof PingMessage) {
                client.send(new PongMessage())
            } else {
                messages << message
                if (message instanceof CompleteMessage) {
                    break
                }
            }
        }

        then:
        messages.findAll { it instanceof NextMessage }.size() == 3
        messages.last() instanceof CompleteMessage
        !client.closed
    }

    void "a subscribe message beyond the maximum number of operations is answered with an error"() {
        given:
        GraphQLWsClient client = start(["graphql.graphql-ws.max-operations": 1])
        client.send(new ConnectionInitMessage())
        assert client.nextResponse() instanceof ConnectionAckMessage

        when:
        client.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload("subscription { counter }")))
        client.send(new SubscribeMessage("2", new SubscribeMessage.SubscribePayload("subscription { counter }")))
        Message response = client.nextResponse()

        then:
        response instanceof ErrorMessage
        response.id == "2"
        ((ErrorMessage) response).payload[0].message == "The connection already runs the maximum number of operations, 1"
        !client.closed
    }

    void "a connection that runs no operation for the idle timeout is closed"() {
        given:
        GraphQLWsClient client = start(["graphql.graphql-ws.idle-timeout": "300ms"])

        when:
        client.send(new ConnectionInitMessage())

        then:
        client.nextResponse() instanceof ConnectionAckMessage
        eventually { client.closed }
        client.closeReason.code == 1000
        client.closeReason.reason == "Idle timeout."
    }

    void "a running operation keeps an idle connection open"() {
        given:
        GraphQLWsClient client = start(["graphql.graphql-ws.idle-timeout": "500ms"])
        client.send(new ConnectionInitMessage())
        assert client.nextResponse() instanceof ConnectionAckMessage

        when: "the subscription runs for about three seconds"
        client.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload("subscription { counter }")))
        List<Message> messages = (1..4).collect { client.nextResponse() }

        then:
        messages.findAll { it instanceof NextMessage }.size() == 3
        messages.last() instanceof CompleteMessage
        eventually { client.closed }
        client.closeReason.reason == "Idle timeout."
    }

    void "a connection whose client cancels its last operation is closed after the idle timeout"() {
        given:
        GraphQLWsClient client = start(["graphql.graphql-ws.idle-timeout": "500ms"])
        client.send(new ConnectionInitMessage())
        assert client.nextResponse() instanceof ConnectionAckMessage

        when: "the client starts and cancels operations several times, the last long before it would end"
        (1..3).each { int i ->
            client.send(new SubscribeMessage(String.valueOf(i), new SubscribeMessage.SubscribePayload("subscription { counter }")))
            assert client.nextResponse() instanceof NextMessage
            client.send(new CompleteMessage(String.valueOf(i)))
        }

        then: "the idle timer is armed again by the cancellation, not by the operation's end"
        eventually { client.closed }
        client.closeReason.code == 1000
        client.closeReason.reason == "Idle timeout."
    }

    void "the WebSocket endpoint can share the path of the HTTP endpoint"() {
        given:
        GraphQLWsClient client = start(["graphql.graphql-ws.path": "/graphql"])
        HttpClient httpClient = embeddedServer.applicationContext.createBean(HttpClient, embeddedServer.URL)

        when:
        client.send(new ConnectionInitMessage())
        Message ack = client.nextResponse()
        client.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload("{ foo }")))
        Message next = client.nextResponse()
        Map http = httpClient.toBlocking().retrieve(HttpRequest.POST("/graphql", [query: "{ foo }"]), Map)

        then:
        ack instanceof ConnectionAckMessage
        ((NextMessage) next).payload == [data: [foo: "bar"]]
        http == [data: [foo: "bar"]]

        cleanup:
        httpClient?.close()
    }

    @Singleton
    @Requires(property = "spec.interceptor", value = "accept")
    static class AcceptingInterceptor implements GraphQLWsConnectionInterceptor {
        @Override
        Publisher<Map<String, Object>> onConnectionInit(Map<String, Object> payload, WebSocketSession session, GraphQLContext context) {
            context.put("user", "alice")
            return Mono.just([user: "alice"] as Map<String, Object>)
        }
    }

    @Singleton
    @Requires(property = "spec.interceptor", value = "token")
    static class TokenInterceptor implements GraphQLWsConnectionInterceptor {
        @Override
        Publisher<Map<String, Object>> onConnectionInit(Map<String, Object> payload, WebSocketSession session, GraphQLContext context) {
            if (payload.token) {
                context.put("user", "user of " + payload.token)
            }
            return Mono.empty()
        }
    }

    @Singleton
    @Requires(property = "spec.interceptor", value = "slow")
    static class SlowInterceptor implements GraphQLWsConnectionInterceptor {
        @Override
        Publisher<Map<String, Object>> onConnectionInit(Map<String, Object> payload, WebSocketSession session, GraphQLContext context) {
            return Mono.delay(Duration.ofMillis(300)).then(Mono.fromCallable {
                context.put("user", "alice")
                return [user: "alice"] as Map<String, Object>
            })
        }
    }

    @Singleton
    @Requires(property = "spec.interceptor", value = "status")
    static class StatusInterceptor implements GraphQLWsConnectionInterceptor {
        @Value('${spec.status}')
        int status

        @Value('${spec.message}')
        String message

        @Override
        Publisher<Map<String, Object>> onConnectionInit(Map<String, Object> payload, WebSocketSession session, GraphQLContext context) {
            return Mono.error(new HttpStatusException(HttpStatus.valueOf(status), message))
        }
    }

    @Singleton
    @Requires(property = "spec.interceptor", value = "hang")
    static class HangingInterceptor implements GraphQLWsConnectionInterceptor {
        static final AtomicBoolean CANCELLED = new AtomicBoolean()

        @Override
        Publisher<Map<String, Object>> onConnectionInit(Map<String, Object> payload, WebSocketSession session, GraphQLContext context) {
            return Mono.<Map<String, Object>> never().doOnCancel { CANCELLED.set(true) }
        }
    }

    @Singleton
    @Requires(property = "spec.interceptor", value = "refuse-operation")
    static class RefusingOperationInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            return CompletableFuture.failedFuture(new HttpStatusException(HttpStatus.FORBIDDEN, "Not for you"))
        }
    }

    @Singleton
    @Requires(property = "spec.interceptor", value = "refuse-with-body")
    static class BodyRefusingOperationInterceptor implements GraphQLInterceptor {
        @Value('${spec.body}')
        String body

        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            // made with a body, the exception has no message
            return CompletableFuture.failedFuture(new HttpStatusException(HttpStatus.FORBIDDEN, (Object) (body ?: null)))
        }
    }

    @Singleton
    @Requires(property = "spec.interceptor", value = "reject")
    static class RejectingInterceptor implements GraphQLWsConnectionInterceptor {
        @Override
        Publisher<Map<String, Object>> onConnectionInit(Map<String, Object> payload, WebSocketSession session, GraphQLContext context) {
            return Mono.error(new IllegalArgumentException("Invalid token"))
        }
    }
}
