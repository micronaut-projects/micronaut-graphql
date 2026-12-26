package io.micronaut.graphql.ws

import graphql.ExecutionResult
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.http.HttpRequest
import io.micronaut.scheduling.ScheduledExecutorTaskScheduler
import io.micronaut.websocket.CloseReason
import io.micronaut.websocket.WebSocketSession
import reactor.core.publisher.Mono
import reactor.core.publisher.Sinks
import spock.lang.Specification

import java.util.concurrent.CompletableFuture

/**
 * Drives the handler with a session whose sends are under the test's control.
 */
class GraphQLWsHandlerSendSpec extends Specification {

    Map<CharSequence, Object> attributes = [:]
    List<CloseReason> closeReasons = []
    Sinks.One<Message> pendingErrorSend = Sinks.one()
    List<Message> sent = []

    WebSocketSession session = Stub() {
        put(_, _) >> { args -> attributes[args[0]] = args[1]; null }
        get(_, _) >> { args -> Optional.ofNullable(attributes[args[0]]) }
        isOpen() >> true
        getId() >> "session"
        send(_) >> { args -> send(args[0] as Message) }
        close(_) >> { args -> closeReasons << (args[0] as CloseReason) }
    }

    GraphQLExecutor executor = Stub() {
        execute(_) >> { CompletableFuture.completedFuture(ExecutionResult.newExecutionResult().data([foo: "bar"]).build()) }
    }

    GraphQLWsHandler handler = new GraphQLWsHandler(Stub(ScheduledExecutorTaskScheduler), executor, new GraphQLWsConfiguration())

    private Mono<Message> send(Message message) {
        sent << message
        if (message instanceof NextMessage) {
            return Mono.error(new IllegalStateException("cannot encode"))
        }
        if (message instanceof ErrorMessage) {
            return pendingErrorSend.asMono()
        }
        return Mono.just(message)
    }

    void "the id of an operation whose send failed is held until the client has been told"() {
        given:
        handler.onOpen(session, HttpRequest.GET("/graphql-ws"))
        Mono.from(handler.onMessage(new ConnectionInitMessage(), session)).block()

        when: "a result cannot be sent and the error message is still being sent"
        Mono.from(handler.onMessage(subscribe("op"), session)).block()

        then:
        sent.last() instanceof ErrorMessage
        state().operations.containsKey("op")

        when: "the client reuses the id meanwhile"
        Mono.from(handler.onMessage(subscribe("op"), session)).block()

        then: "it is refused, so the pending error cannot reach a new operation"
        closeReasons*.code == [4409]

        when: "the error message has been sent"
        closeReasons.clear()
        pendingErrorSend.tryEmitValue(sent.last())

        then: "the id is released and can be used again"
        !state().operations.containsKey("op")

        when:
        Mono.from(handler.onMessage(subscribe("op"), session)).block()

        then:
        closeReasons.isEmpty()
    }

    void "cancelling an operation whose error message is being sent releases its id"() {
        given:
        handler.onOpen(session, HttpRequest.GET("/graphql-ws"))
        Mono.from(handler.onMessage(new ConnectionInitMessage(), session)).block()
        Mono.from(handler.onMessage(subscribe("op"), session)).block()

        expect: "the error message is being sent"
        pendingErrorSend.currentSubscriberCount() == 1

        when: "the client completes the operation"
        Mono.from(handler.onMessage(new CompleteMessage("op"), session)).block()

        then: "the send is cancelled and the id released"
        pendingErrorSend.currentSubscriberCount() == 0
        !state().operations.containsKey("op")

        when: "the cancelled error send would have completed"
        pendingErrorSend.tryEmitValue(sent.last())

        then: "nothing is released twice, and the id can be used"
        Mono.from(handler.onMessage(subscribe("op"), session)).block() == null
        closeReasons.isEmpty()
    }

    void "an operation that #how while it starts is cancelled, and sends nothing"() {
        given: "an executor that runs the operation on the thread that subscribes to it"
        def result = new CompletableFuture<ExecutionResult>()
        GraphQLWsHandler starting = null
        GraphQLExecutor synchronous = Stub() {
            execute(_) >> {
                stop.call(starting, session)
                if (!pending) {
                    result.complete(ExecutionResult.newExecutionResult().data([foo: "bar"]).build())
                }
                return result
            }
        }
        starting = new GraphQLWsHandler(Stub(ScheduledExecutorTaskScheduler), synchronous, new GraphQLWsConfiguration())
        starting.onOpen(session, HttpRequest.GET("/graphql-ws"))
        Mono.from(starting.onMessage(new ConnectionInitMessage(), session)).block()
        sent.clear()

        when:
        Mono.from(starting.onMessage(subscribe("op"), session)).block()

        then:
        sent.isEmpty()
        state().operations.isEmpty()
        !pending || result.isCancelled()

        where:
        [how, stop, pending] << [
                [["the client completes", { handler, session -> Mono.from(handler.onMessage(new CompleteMessage("op"), session)).block() }],
                 ["is of a connection that closes", { handler, session -> handler.onClose(session, CloseReason.NORMAL) }]],
                [true, false]
        ].combinations { it[0] + [it[1]] }
    }

    private GraphQLWsHandler.SessionState state() {
        return attributes[GraphQLWsHandler.STATE_KEY] as GraphQLWsHandler.SessionState
    }

    private static SubscribeMessage subscribe(String id) {
        return new SubscribeMessage(id, new SubscribeMessage.SubscribePayload("{ foo }"))
    }
}
