package io.micronaut.graphql.ws

import graphql.ExecutionInput
import io.micronaut.graphql.GraphQLExecutionInputCustomizer
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Primary
import io.micronaut.context.annotation.Requires
import io.micronaut.core.async.publisher.Publishers
import io.micronaut.http.HttpRequest
import io.micronaut.http.MutableHttpResponse
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.websocket.WebSocketClient
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import io.micronaut.http.context.ServerRequestContext
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Specification

class GraphQLWsHandlerSpec extends Specification {

    @AutoCleanup
    EmbeddedServer embeddedServer

    GraphQLWsClient graphQLWsClient

    WebSocketClient wsClient

    def setup() {
        GraphQLWsFactory.CANCELLED.set(0)
        embeddedServer = ApplicationContext.run(EmbeddedServer, ["spec.name": GraphQLWsHandlerSpec.simpleName], "websocket") as EmbeddedServer
        wsClient = embeddedServer.applicationContext.createBean(WebSocketClient, embeddedServer.getURI())
        graphQLWsClient = connect()
    }

    private GraphQLWsClient connect() {
        return Flux.from(wsClient.connect(GraphQLWsClient, "/graphql-ws")).blockFirst()
    }

    private static Message initialise(GraphQLWsClient client) {
        client.send(new ConnectionInitMessage())
        return client.nextResponse()
    }

    private static boolean eventually(Closure<Boolean> condition) {
        long deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) {
                return true
            }
            Thread.sleep(50)
        }
        return condition()
    }

    void "connection initialization"() {
        given:
        Message request = new ConnectionInitMessage();

        when: "a connection is initialized"
        graphQLWsClient.send(request)
        Message ack = graphQLWsClient.nextResponse()

        then: "the server responds with an ack"
        ack instanceof ConnectionAckMessage
    }

    void "connection initialization timeout"() {
        when: "no connection is initialized before the configured timeout"
        Thread.sleep(6000)

        then: "the socket is closed with an error response"
        graphQLWsClient.nextResponse() == null
        graphQLWsClient.closed
        graphQLWsClient.closeReason.getCode() == 4408
        graphQLWsClient.closeReason.getReason() == "Connection initialisation timeout."
    }

    void "client sends multiple connection requests"() {
        given:
        Message request1 = new ConnectionInitMessage()
        Message request2 = new ConnectionInitMessage()

        when: "a connection init is received on an already established connection"
        graphQLWsClient.send(request1)
        Message ack = graphQLWsClient.nextResponse()
        graphQLWsClient.send(request2)

        then: "the socket is closed with an error response"
        ack instanceof ConnectionAckMessage
        graphQLWsClient.nextResponse() == null
        graphQLWsClient.closed
        graphQLWsClient.closeReason.getCode() == 4429
        graphQLWsClient.closeReason.getReason() == "Too many initialisation requests."
    }

    void "client sends heartbeat" () {
        given:
        Message connect = new ConnectionInitMessage()
        Message ping = new PingMessage()

        when:
        graphQLWsClient.send(connect)
        Message ack = graphQLWsClient.nextResponse()

        then:
        ack instanceof ConnectionAckMessage

        when: "a heartbeat ping message is received"
        graphQLWsClient.send(ping)
        Message pong = graphQLWsClient.nextResponse()

        then: "a heartbeat pong message is sent in response"
        pong instanceof PongMessage
    }

    void "client subscribes to a single-result query operation and receives result" () {
        given:
        Message connect = new ConnectionInitMessage()
        Message subscribe = new SubscribeMessage("query_id", new SubscribeMessage.SubscribePayload("query{ foo }"));

        when:
        graphQLWsClient.send(connect)
        graphQLWsClient.nextResponse()
        graphQLWsClient.send(subscribe)
        Message nextResult = graphQLWsClient.nextResponse()
        Message completeResult = graphQLWsClient.nextResponse()

        then:
        nextResult != null && nextResult instanceof NextMessage && nextResult.getPayload().get("data") == [foo: "bar"]
        completeResult != null && completeResult instanceof CompleteMessage && "query_id" == completeResult.getId()
    }

    void "client subscribes to a mutation operation and receives result" () {
        given:
        Message connect = new ConnectionInitMessage()
        Message subscribe = new SubscribeMessage("change_id", new SubscribeMessage.SubscribePayload("mutation{ change( newValue: \"Value_B\" ){ current old }}"));

        when:
        graphQLWsClient.send(connect)
        graphQLWsClient.nextResponse()
        graphQLWsClient.send(subscribe)
        Message nextResult = graphQLWsClient.nextResponse()
        Message completeResult = graphQLWsClient.nextResponse()

        then:
        nextResult != null && nextResult instanceof NextMessage && nextResult.getPayload().get("data") == [change: [current: "Value_B", old: ["Value_A"]]]
        completeResult != null && completeResult instanceof CompleteMessage && "change_id" == completeResult.getId()
    }

    void "client subscribes to a mutation operation that uses a customizer that evaluates the http request and receives result" () {
        given:
        Message connect = new ConnectionInitMessage()
        Message subscribe = new SubscribeMessage("change_id", new SubscribeMessage.SubscribePayload("mutation{ change( newValue: \"\$[path]\" ){ current old }}"));

        when:
        graphQLWsClient.send(connect)
        graphQLWsClient.nextResponse()
        graphQLWsClient.send(subscribe)
        Message nextResult = graphQLWsClient.nextResponse()
        Message completeResult = graphQLWsClient.nextResponse()

        then:
        nextResult != null && nextResult instanceof NextMessage && nextResult.getPayload().get("data") == [change: [current: "/graphql-ws", old: ["Value_A"]]]
        completeResult != null && completeResult instanceof CompleteMessage && "change_id" == completeResult.getId()
    }

    void "client subscribes to an operation whose invocation throws and can reuse the id" () {
        given:
        initialise(graphQLWsClient)

        when:
        graphQLWsClient.send(new SubscribeMessage("throw_id", new SubscribeMessage.SubscribePayload("{ foo } # throw")))
        Message errorResult = graphQLWsClient.nextResponse()

        then: "the operation ends with an error message"
        errorResult instanceof ErrorMessage
        errorResult.id == "throw_id"
        !graphQLWsClient.closed

        when: "the id is used again"
        graphQLWsClient.send(new SubscribeMessage("throw_id", new SubscribeMessage.SubscribePayload("{ foo }")))
        Message nextResult = graphQLWsClient.nextResponse()
        Message completeResult = graphQLWsClient.nextResponse()

        then: "the id was released"
        nextResult instanceof NextMessage
        nextResult.getPayload().get("data") == [foo: "bar"]
        completeResult instanceof CompleteMessage
        !graphQLWsClient.closed
    }

    void "client subscribes to an operation whose invocation reads the reactor context" () {
        given:
        initialise(graphQLWsClient)

        when:
        graphQLWsClient.send(new SubscribeMessage("change_id", new SubscribeMessage.SubscribePayload("mutation{ change( newValue: \"\$[contextPath]\" ){ current }}")))
        Message nextResult = graphQLWsClient.nextResponse()

        then: "the originating request is in the context the operation runs with"
        nextResult instanceof NextMessage
        nextResult.getPayload().get("data") == [change: [current: "/graphql-ws"]]
    }

    void "client receives an error message when a result cannot be sent" () {
        given:
        initialise(graphQLWsClient)

        when:
        graphQLWsClient.send(new SubscribeMessage("unencodable_id", new SubscribeMessage.SubscribePayload("{ unencodable }")))
        Message result = graphQLWsClient.nextResponse()

        then: "the operation ends with an error message"
        result instanceof ErrorMessage
        result.id == "unencodable_id"
        !graphQLWsClient.closed

        when: "the id is used again"
        graphQLWsClient.send(new SubscribeMessage("unencodable_id", new SubscribeMessage.SubscribePayload("{ foo }")))

        then: "it was released"
        graphQLWsClient.nextResponse() instanceof NextMessage
    }

    void "client subscribes to an operation with invalid query and receives error result" () {
        given:
        Message connect = new ConnectionInitMessage()
        Message subscribe = new SubscribeMessage("query_id", new SubscribeMessage.SubscribePayload("foo"));

        when:
        graphQLWsClient.send(connect)
        graphQLWsClient.nextResponse()
        graphQLWsClient.send(subscribe)
        Message errorResult = graphQLWsClient.nextResponse()

        then:
        errorResult != null && errorResult instanceof ErrorMessage && errorResult.getPayload() != null && !errorResult.getPayload().isEmpty() && "query_id" == errorResult.getId()
        graphQLWsClient.nextResponse() == null
    }

    void "client subscribes to a long-running subscription operation and receive all results" () {
        given:
        Message connect = new ConnectionInitMessage()
        Message subscribe = new SubscribeMessage("counter_id", new SubscribeMessage.SubscribePayload("subscription{ counter }"));

        when:
        graphQLWsClient.send(connect)
        graphQLWsClient.nextResponse()
        graphQLWsClient.send(subscribe)
        Message nextResult1 = graphQLWsClient.nextResponse()
        Message nextResult2 = graphQLWsClient.nextResponse()
        Message nextResult3 = graphQLWsClient.nextResponse()
        Message completeResult = graphQLWsClient.nextResponse()

        then:
        nextResult1 != null && nextResult1 instanceof NextMessage && nextResult1.getPayload().get("data") == [counter: 0]
        nextResult2 != null && nextResult2 instanceof NextMessage && nextResult2.getPayload().get("data") == [counter: 1]
        nextResult3 != null && nextResult3 instanceof NextMessage && nextResult3.getPayload().get("data") == [counter: 2]
        completeResult != null && completeResult instanceof CompleteMessage && "counter_id" == completeResult.getId()
    }

    void "client subscribes to a long-running subscription operation and completes after 1 result" () {
        given:
        Message connect = new ConnectionInitMessage()
        Message subscribe = new SubscribeMessage("counter_id", new SubscribeMessage.SubscribePayload("subscription{ counter }"));

        when:
        graphQLWsClient.send(connect)
        graphQLWsClient.nextResponse()
        graphQLWsClient.send(subscribe)
        Message nextResult1 = graphQLWsClient.nextResponse()
        graphQLWsClient.send(new CompleteMessage("counter_id"))
        List<Message> responses = new ArrayList<>()
        while(true) {
            Message next = graphQLWsClient.nextResponse()
            if (next == null) {
                break
            }
            responses.add(next)
        }

        then:
        nextResult1 != null && nextResult1 instanceof NextMessage && nextResult1.getPayload().get("data") == [counter: 0]
        responses.stream().noneMatch(message -> message instanceof CompleteMessage)

        and: "the operation is cancelled at once, so no further results arrive"
        responses.isEmpty()
        GraphQLWsFactory.CANCELLED.get() == 1
    }

    void "client pings while a subscription runs and receives a pong before the next result" () {
        given:
        initialise(graphQLWsClient)

        when:
        graphQLWsClient.send(new SubscribeMessage("counter_id", new SubscribeMessage.SubscribePayload("subscription{ counter }")))
        graphQLWsClient.send(new PingMessage())
        Message first = graphQLWsClient.nextResponse()

        then: "the running subscription does not hold back the next message"
        first instanceof PongMessage
    }

    void "client runs two subscriptions at once on one connection" () {
        given:
        initialise(graphQLWsClient)

        when:
        graphQLWsClient.send(new SubscribeMessage("a", new SubscribeMessage.SubscribePayload("subscription{ counter }")))
        graphQLWsClient.send(new SubscribeMessage("b", new SubscribeMessage.SubscribePayload("subscription{ counter }")))
        List<Message> responses = []
        8.times { responses << graphQLWsClient.nextResponse() }

        then:
        responses.findAll { it instanceof NextMessage }*.id.countBy { it } == [a: 3, b: 3]
        responses.findAll { it instanceof CompleteMessage }*.id.toSet() == ["a", "b"] as Set
    }

    void "two connections use the same operation id independently" () {
        given:
        GraphQLWsClient other = connect()
        initialise(graphQLWsClient)
        initialise(other)

        when:
        graphQLWsClient.send(new SubscribeMessage("same_id", new SubscribeMessage.SubscribePayload("subscription{ counter }")))
        other.send(new SubscribeMessage("same_id", new SubscribeMessage.SubscribePayload("subscription{ counter }")))
        Message firstResult = graphQLWsClient.nextResponse()
        Message otherResult = other.nextResponse()

        then:
        firstResult instanceof NextMessage
        otherResult instanceof NextMessage
        !graphQLWsClient.closed
        !other.closed

        when: "one connection completes the operation"
        graphQLWsClient.send(new CompleteMessage("same_id"))
        Message otherSecond = other.nextResponse()

        then: "the other connection's operation runs on"
        otherSecond instanceof NextMessage
        otherSecond.getPayload().get("data") == [counter: 1]

        cleanup:
        other?.close()
    }

    void "closing the connection cancels its operations" () {
        given:
        initialise(graphQLWsClient)
        graphQLWsClient.send(new SubscribeMessage("counter_id", new SubscribeMessage.SubscribePayload("subscription{ counter }")))
        graphQLWsClient.nextResponse()

        when:
        graphQLWsClient.close()

        then:
        eventually { GraphQLWsFactory.CANCELLED.get() == 1 }
    }

    void "client receives field errors with partial data in a next message" () {
        given:
        initialise(graphQLWsClient)

        when:
        graphQLWsClient.send(new SubscribeMessage("query_id", new SubscribeMessage.SubscribePayload("query{ foo partial }")))
        Message nextResult = graphQLWsClient.nextResponse()
        Message completeResult = graphQLWsClient.nextResponse()

        then:
        nextResult instanceof NextMessage
        nextResult.getPayload().get("data") == [foo: "bar", partial: null]
        !(nextResult.getPayload().get("errors") as List).isEmpty()
        completeResult instanceof CompleteMessage
    }

    void "reject subscription without a connection" () {
        given:
        Message subscribe = new SubscribeMessage("12345", new SubscribeMessage.SubscribePayload("foo"))

        when: "a subscribe message is received without a connection"
        graphQLWsClient.send(subscribe)

        then: "the socket is closed with a an unauthorized error"
        graphQLWsClient.nextResponse() == null
        graphQLWsClient.closed
        graphQLWsClient.closeReason.getCode() == 4401
        graphQLWsClient.closeReason.getReason() == "Unauthorized."
    }

    void "reject duplicate subscriptions" () {
        given:
        Message connect = new ConnectionInitMessage()
        Message subscribe1 = new SubscribeMessage("counter_id", new SubscribeMessage.SubscribePayload("subscription{ counter }"));
        Message subscribe2 = new SubscribeMessage("counter_id", new SubscribeMessage.SubscribePayload("subscription{ counter }"));

        when:
        graphQLWsClient.send(connect)
        graphQLWsClient.nextResponse()
        graphQLWsClient.send(subscribe1)
        graphQLWsClient.send(subscribe2)
        Message response = graphQLWsClient.nextResponse()
        while(response != null) {
            response = graphQLWsClient.nextResponse()
        }

        then: "the socket is closed with a subscriber already exists error"
        graphQLWsClient.closed
        graphQLWsClient.closeReason.getCode() == 4409
        graphQLWsClient.closeReason.getReason() == "Subscriber for counter_id already exists."
    }

    void "reject invalid message" () {
        given:
        Map<String, Object> invalidMessage = Map.of("foo", "bar")

        when:
        graphQLWsClient.send(invalidMessage)
        graphQLWsClient.nextResponse()

        then:
        graphQLWsClient.closed
        graphQLWsClient.closeReason.getCode() == 4400
        graphQLWsClient.closeReason.getReason() == "Invalid message."

    }

    void "reject invalid type message" () {
        given:
        Map<String, Object> invalidMessage = Map.of("type", "foo", "id", "12345")

        when:
        graphQLWsClient.send(invalidMessage)
        graphQLWsClient.nextResponse()

        then:
        graphQLWsClient.closed
        graphQLWsClient.closeReason.getCode() == 4400
        graphQLWsClient.closeReason.getReason() == "Invalid message."

    }

}

@Singleton
@Primary
@Requires(property = "spec.name", value = "GraphQLWsHandlerSpec")
class SetValueFromRequestInputCustomizer implements GraphQLExecutionInputCustomizer {
    private final static String PATH_PLACEHOLDER = "\$[path]"
    private final static String CONTEXT_PATH_PLACEHOLDER = "\$[contextPath]"

    @Override
    Publisher<ExecutionInput> customize(ExecutionInput executionInput, HttpRequest httpRequest,
                                        MutableHttpResponse<String> httpResponse) {
        if (executionInput.getQuery().contains("# throw")) {
            throw new IllegalStateException("Customizer failed")
        }
        if (executionInput.getQuery().contains(CONTEXT_PATH_PLACEHOLDER)) {
            return Mono.deferContextual { context ->
                String path = context.<HttpRequest<?>>getOrEmpty(ServerRequestContext.KEY).map { it.path }.orElse("none")
                Mono.just(executionInput.transform({
                    builder -> builder.query(executionInput.getQuery().replace(CONTEXT_PATH_PLACEHOLDER, path))
                }))
            }
        }
        if (executionInput.getQuery().contains(PATH_PLACEHOLDER)) {
            return Publishers.just(executionInput.transform({
                builder -> builder.query(executionInput.getQuery().replace(PATH_PLACEHOLDER, httpRequest.getPath()))
            }))
        } else {
            return Publishers.just(executionInput)
        }
    }
}
