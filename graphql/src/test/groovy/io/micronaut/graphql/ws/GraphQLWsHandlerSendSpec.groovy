package io.micronaut.graphql.ws

import graphql.ExecutionResult
import io.micronaut.graphql.GraphQLExecutionConfiguration
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.http.HttpRequest
import io.micronaut.scheduling.ScheduledExecutorTaskScheduler
import io.micronaut.websocket.CloseReason
import io.micronaut.websocket.WebSocketSession
import reactor.core.Disposable
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import reactor.core.publisher.Sinks
import spock.lang.Specification

import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ScheduledFuture
import java.util.function.BiFunction

/**
 * Drives the handler with a session whose sends are under the test's control.
 */
class GraphQLWsHandlerSendSpec extends Specification {

    Map<CharSequence, Object> attributes = [:]
    List<CloseReason> closeReasons = []
    Sinks.One<Message> pendingErrorSend = Sinks.one()
    List<Message> sent = []

    boolean open = true
    Runnable initTimeout

    WebSocketSession session = Stub() {
        put(_, _) >> { args -> attributes[args[0]] = args[1]; null }
        get(_, _) >> { args -> Optional.ofNullable(attributes[args[0]]) }
        isOpen() >> { open }
        getId() >> "session"
        getSubprotocol() >> Optional.of("graphql-transport-ws")
        send(_) >> { args -> send(args[0] as Message) }
        sendAsync(_) >> { args -> send(args[0] as Message).toFuture() }
        close(_) >> { args -> closeReasons << (args[0] as CloseReason) }
    }

    GraphQLExecutor executor = Stub() {
        execute(_) >> { CompletableFuture.completedFuture(ExecutionResult.newExecutionResult().data([foo: "bar"]).build()) }
    }

    ScheduledExecutorTaskScheduler scheduler = Stub() {
        schedule(_ as Duration, _ as Runnable) >> { Duration delay, Runnable task -> initTimeout = task; Stub(ScheduledFuture) }
    }

    GraphQLWsHandler handler = handler(executor)

    private GraphQLWsHandler handler(GraphQLExecutor executor) {
        return new GraphQLWsHandler(scheduler, executor, new GraphQLWsConfiguration(), [], new GraphQLExecutionConfiguration())
    }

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

    void "the error message of a result that cannot be sent is the configured one"() {
        given:
        GraphQLWsHandler configured = new GraphQLWsHandler(Stub(ScheduledExecutorTaskScheduler), executor,
                new GraphQLWsConfiguration(), [], executionConfiguration("Send broke (configured)"))
        pendingErrorSend.tryEmitEmpty()
        configured.onOpen(session, HttpRequest.GET("/graphql-ws"))
        Mono.from(configured.onMessage(new ConnectionInitMessage(), session)).block()

        when:
        Mono.from(configured.onMessage(subscribe("op"), session)).block()

        then:
        sent.last() instanceof ErrorMessage
        ((ErrorMessage) sent.last()).payload == [[message: "Send broke (configured)"]]
    }

    void "the error message of an operation that fails is the configured one"() {
        given:
        GraphQLExecutor failing = Stub() {
            execute(_) >> { CompletableFuture.failedFuture(new IllegalStateException("secret detail")) }
        }
        GraphQLWsHandler configured = new GraphQLWsHandler(Stub(ScheduledExecutorTaskScheduler), failing,
                new GraphQLWsConfiguration(), [], executionConfiguration("Execution broke (configured)"))
        pendingErrorSend.tryEmitEmpty()
        configured.onOpen(session, HttpRequest.GET("/graphql-ws"))
        Mono.from(configured.onMessage(new ConnectionInitMessage(), session)).block()

        when:
        Mono.from(configured.onMessage(subscribe("op"), session)).block()

        then:
        sent.last() instanceof ErrorMessage
        ((ErrorMessage) sent.last()).payload == [[message: "Execution broke (configured)"]]
    }

    private static GraphQLExecutionConfiguration executionConfiguration(String defaultMessage) {
        GraphQLExecutionConfiguration configuration = new GraphQLExecutionConfiguration()
        configuration.errors.defaultMessage = defaultMessage
        return configuration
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

    void "the id of a subscribe message with both a query and a documentId is held until the client has been told"() {
        given:
        handler.onOpen(session, HttpRequest.GET("/graphql-ws"))
        Mono.from(handler.onMessage(new ConnectionInitMessage(), session)).block()
        def both = new SubscribeMessage("op", new SubscribeMessage.SubscribePayload("{ foo }", "doc", null, null, null))

        when: "the error message is still being sent"
        Mono.from(handler.onMessage(both, session)).subscribe()

        then:
        sent.last() instanceof ErrorMessage
        state().operations.containsKey("op")

        when: "the client reuses the id meanwhile"
        Mono.from(handler.onMessage(subscribe("op"), session)).block()

        then: "it is refused"
        closeReasons*.code == [4409]

        when: "the error message has been sent"
        closeReasons.clear()
        pendingErrorSend.tryEmitValue(sent.last())

        then: "the id is released"
        !state().operations.containsKey("op")
    }

    void "completing a subscribe message with both a query and a documentId cancels its error message before the id is reused"() {
        given:
        handler.onOpen(session, HttpRequest.GET("/graphql-ws"))
        Mono.from(handler.onMessage(new ConnectionInitMessage(), session)).block()
        def both = new SubscribeMessage("op", new SubscribeMessage.SubscribePayload("{ foo }", "doc", null, null, null))

        when: "the error message is still being sent"
        Mono.from(handler.onMessage(both, session)).subscribe()

        then:
        pendingErrorSend.currentSubscriberCount() == 1
        state().operations.containsKey("op")

        when: "the client completes the operation"
        Mono.from(handler.onMessage(new CompleteMessage("op"), session)).block()

        then: "the send is cancelled and the id released"
        pendingErrorSend.currentSubscriberCount() == 0
        !state().operations.containsKey("op")

        when: "the id is reused, and the cancelled send would have completed"
        Mono.from(handler.onMessage(subscribe("op"), session)).block()
        pendingErrorSend.tryEmitValue(sent.last())

        then: "the new operation runs"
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

    void "rejects server-only messages from client, echoes ping payload, and caps 4409 close reason"() {
        given:
        handler.onOpen(session, HttpRequest.GET("/graphql-ws"))
        Mono.from(handler.onMessage(new ConnectionInitMessage(), session)).block()

        when: "client sends a ping with a payload"
        def ping = new PingMessage([token: "abc"])
        Mono.from(handler.onMessage(ping, session)).block()

        then: "pong echoes the payload"
        sent.last() instanceof PongMessage
        ((PongMessage) sent.last()).payload == [token: "abc"]

        when: "client subscribes with a very long operation id twice"
        String longId = "x" * 200
        Mono.from(handler.onMessage(subscribe(longId), session)).block()
        Mono.from(handler.onMessage(subscribe(longId), session)).block()

        then: "4409 close reason stays within 123 UTF-8 bytes"
        closeReasons.last().code == 4409
        closeReasons.last().reason.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 123

        when: "client sends a server-only ConnectionAckMessage"
        closeReasons.clear()
        Mono.from(handler.onMessage(new ConnectionAckMessage(), session)).block()

        then:
        closeReasons*.code == [4400]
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
        starting = handler(synchronous)
        starting.onOpen(session, HttpRequest.GET("/graphql-ws"))
        Mono.from(starting.onMessage(new ConnectionInitMessage(), session)).block()
        sent.clear()

        when:
        Mono.from(starting.onMessage(subscribe("op"), session)).block()

        then:
        sent.isEmpty()
        !starting.state(session)?.operations
        !pending || result.isCancelled()

        where:
        [how, stop, pending] << [
                [["the client completes", { handler, session -> Mono.from(handler.onMessage(new CompleteMessage("op"), session)).block() }],
                 ["is of a connection that closes", { handler, session -> handler.onClose(session, CloseReason.NORMAL) }]],
                [true, false]
        ].combinations { it[0] + [it[1]] }
    }

    void "the connection keeps no state when its close is handled before its open"() {
        when: "the handlers of a connection that closed at once run in the other order"
        open = false
        handler.onClose(session, CloseReason.NORMAL)
        handler.onOpen(session, HttpRequest.GET("/graphql-ws"))

        then:
        handler.state(session) == null
    }

    void "the initialisation timeout drops the state of a connection whose close was handled before its open"() {
        when: "the connection is still closing when its open is handled"
        handler.onClose(session, CloseReason.NORMAL)
        handler.onOpen(session, HttpRequest.GET("/graphql-ws"))

        then:
        handler.state(session) != null

        when: "it has closed when the timeout runs"
        open = false
        initTimeout.run()

        then:
        handler.state(session) == null
    }

    void "the operations of a connection are cancelled outside its lock when #how"() {
        given: "an operation whose cancellation tells whether it runs under the lock of the connection"
        handler.onOpen(session, HttpRequest.GET("/graphql-ws"))
        Mono.from(handler.onMessage(new ConnectionInitMessage(), session)).block()
        GraphQLWsHandler.SessionState state = state()
        List<Boolean> locked = []
        state.admit("op", { locked << Thread.holdsLock(state) } as Disposable)

        when:
        stop.call(handler, session)

        then:
        locked == [false]
        state.operations.isEmpty()

        where:
        how                              | stop
        "the client completes them"      | { handler, session -> Mono.from(handler.onMessage(new CompleteMessage("op"), session)).block() }
        "the connection closes"          | { handler, session -> handler.onClose(session, CloseReason.NORMAL) }
    }

    void "the events of a subscription whose result arrives as the client completes it are cancelled"() {
        given: "an execution that has completed, but whose result has yet to reach the operation"
        BiFunction<ExecutionResult, Throwable, ?> deliver = null
        def completing = new CompletableFuture<ExecutionResult>() {
            @Override
            <U> CompletableFuture<U> handle(BiFunction<? super ExecutionResult, Throwable, ? extends U> fn) {
                deliver = fn
                return new CompletableFuture<U>()
            }

            @Override
            boolean cancel(boolean mayInterruptIfRunning) {
                return false
            }
        }
        GraphQLWsHandler subscribed = handler({ GraphQLRequest request -> completing } as GraphQLExecutor)
        boolean cancelled = false
        Flux<ExecutionResult> events = Flux.<ExecutionResult> never().doOnCancel { cancelled = true }
        subscribed.onOpen(session, HttpRequest.GET("/graphql-ws"))
        Mono.from(subscribed.onMessage(new ConnectionInitMessage(), session)).block()
        Mono.from(subscribed.onMessage(subscribe("op"), session)).block()

        when: "the client completes the operation, and then the result reaches it"
        Mono.from(subscribed.onMessage(new CompleteMessage("op"), session)).block()
        deliver.apply(ExecutionResult.newExecutionResult().data(events).build(), null)

        then:
        cancelled
    }

    private GraphQLWsHandler.SessionState state() {
        return handler.state(session)
    }

    private static SubscribeMessage subscribe(String id) {
        return new SubscribeMessage(id, new SubscribeMessage.SubscribePayload("{ foo }"))
    }
}
