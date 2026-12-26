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
package io.micronaut.graphql.client.transport

import io.micronaut.graphql.client.it.FailingClient
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.json.JsonMapper
import io.micronaut.websocket.CloseReason
import io.micronaut.websocket.WebSocketClient
import io.micronaut.websocket.WebSocketSession
import io.micronaut.websocket.exceptions.WebSocketSessionException
import org.reactivestreams.Publisher
import org.reactivestreams.Subscription
import reactor.core.Disposable
import reactor.core.publisher.Mono
import reactor.core.publisher.Sinks
import reactor.core.scheduler.Schedulers
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll
import spock.util.concurrent.PollingConditions

import java.security.MessageDigest
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Supplier

class WebSocketGraphQLClientTransportSpec extends Specification {

    @Shared
    @AutoCleanup
    io.micronaut.context.ApplicationContext context = io.micronaut.context.ApplicationContext.run()

    /**
     * What a callback throws: the second is one that Reactor throws rather than signals.
     */
    static final List<Throwable> FAILURES = [new IllegalStateException("failed"), new NoClassDefFoundError("example/Missing")]

    JsonMapper jsonMapper = context.getBean(JsonMapper)
    List<FakeEndpoint> endpoints = new CopyOnWriteArrayList<>()
    List<Map<String, String>> upgradeHeaders = new CopyOnWriteArrayList<>()
    List<Disposable> subscriptions = []
    /**
     * Runs as a connection is opened.
     */
    volatile Runnable onConnect

    def cleanup() {
        subscriptions*.dispose()
    }

    WebSocketClient client() {
        Stub(WebSocketClient) {
            connect(GraphQLWsClientEndpoint, _ as MutableHttpRequest) >> { Class type, MutableHttpRequest request ->
                Runnable action = onConnect
                onConnect = null
                action?.run()
                upgradeHeaders << [Authorization: request.headers.get("Authorization")]
                FakeEndpoint endpoint = new FakeEndpoint(jsonMapper)
                endpoints << endpoint
                (Publisher) Mono.just(endpoint)
            }
        }
    }

    WebSocketGraphQLClientTransport transport(Supplier<Publisher<Map<String, Object>>> params = { Mono.empty() }) {
        new WebSocketGraphQLClientTransport(client(), "/graphql-ws", jsonMapper, Duration.ofSeconds(10), params)
    }

    static GraphQLClientRequest request(String name) {
        new GraphQLClientRequest("subscription { " + name + " }", null, Map.of(), Map.of())
    }

    void "subscriptions share a connection only when they open it with the same headers"() {
        given:
        def transport = transport()

        when:
        subscriptions << transport.executeSubscription(request("a"), ["Authorization": "Bearer alice"]).subscribe()
        subscriptions << transport.executeSubscription(request("b"), ["Authorization": "Bearer bob"]).subscribe()
        subscriptions << transport.executeSubscription(request("c"), ["Authorization": "Bearer alice"]).subscribe()
        endpoints*.acknowledge()

        then: 'one connection for each caller'
        endpoints.size() == 2
        upgradeHeaders*.get("Authorization") == ["Bearer alice", "Bearer bob"]

        and: "each caller's subscriptions are sent on its own connection"
        endpoints[0].subscribed().collect { it.payload.query } == ["subscription { a }", "subscription { c }"]
        endpoints[1].subscribed().collect { it.payload.query } == ["subscription { b }"]

        cleanup:
        transport.close()
    }

    void "subscriptions share a connection only when their connection_init payloads are the same"() {
        given:
        def tokens = ["alice", "bob", "alice"].iterator()
        def transport = transport({ Mono.just([token: tokens.next()] as Map<String, Object>) })

        when:
        3.times { subscriptions << transport.executeSubscription(request("s" + it), [:]).subscribe() }
        endpoints*.acknowledge()

        then:
        endpoints.size() == 2
        endpoints*.init().collect { it.payload.token } == ["alice", "bob"]
        endpoints[0].subscribed().size() == 2
        endpoints[1].subscribed().size() == 1

        cleanup:
        transport.close()
    }

    void "a subscription registered while the acknowledgement is processed is sent once"() {
        given:
        def transport = transport()
        subscriptions << transport.executeSubscription(request("first"), [:]).subscribe()
        subscriptions << transport.executeSubscription(request("second"), [:]).subscribe()
        FakeEndpoint endpoint = endpoints[0]
        // the third subscription registers while the acknowledgement sends the first, so that the
        // acknowledgement, which goes on to the others, finds it registered too
        endpoint.onFirstSubscribe = {
            subscriptions << transport.executeSubscription(request("third"), [:]).subscribe()
        }

        when:
        endpoint.acknowledge()

        then: 'each subscription is sent once'
        endpoints.size() == 1
        endpoint.subscribed().collect { it.payload.query }.sort() == ["subscription { first }", "subscription { second }",
                                                                       "subscription { third }"]

        cleanup:
        transport.close()
    }

    void "a cancelled subscription that was never sent is not completed on the connection"() {
        given:
        def transport = transport()
        def first = transport.executeSubscription(request("first"), [:]).subscribe()
        subscriptions << transport.executeSubscription(request("second"), [:]).subscribe()

        when:
        first.dispose()
        endpoints[0].acknowledge()

        then:
        endpoints[0].sent.findAll { it.type == "complete" }.isEmpty()
        endpoints[0].subscribed().collect { it.payload.query } == ["subscription { second }"]

        cleanup:
        transport.close()
    }

    void "short subscriptions that end on a long-lived connection leave nothing on it"() {
        given:
        def transport = transport()
        subscriptions << transport.executeSubscription(request("long"), [:]).subscribe()
        FakeEndpoint endpoint = endpoints[0]
        endpoint.acknowledge()

        when: "fifty short subscriptions end in each way a subscription ends, while the long one runs"
        50.times { i ->
            def shortLived = transport.executeSubscription(request("short" + i), [:]).subscribe()
            String id = endpoint.subscribed().last().id
            switch (i % 3) {
                case 0 -> endpoint.listener.onMessage('{"type":"complete","id":"' + id + '"}')
                case 1 -> endpoint.listener.onMessage('{"type":"error","id":"' + id + '","payload":[{"message":"boom"}]}')
                default -> shortLived.dispose()
            }
        }

        then: "they shared the one connection, which holds only the long subscription"
        endpoints.size() == 1
        endpoint.subscribed().size() == 51
        def connection = transport.connections.values().first()
        connection.operations.keySet() == [endpoint.subscribed().first().id] as Set
        transport.operations.size() == 1

        and: "no collection of the connection keeps the ended subscriptions"
        connection.class.declaredFields
                .findAll { Collection.isAssignableFrom(it.type) || Map.isAssignableFrom(it.type) }
                .collectEntries { field ->
                    field.accessible = true
                    def value = field.get(connection)
                    [(field.name): value instanceof Map ? value.size() : ((Collection) value).size()]
                }
                .every { name, size -> size <= 1 }

        and: "only the cancelled ones were completed by the client"
        endpoint.sent.findAll { it.type == "complete" }.size() == 16

        cleanup:
        transport.close()
    }

    void "a subscription cancelled while its subscribe message is written is never completed before it"() {
        given: "a long subscription keeps the connection open"
        def transport = transport()
        subscriptions << transport.executeSubscription(request("long"), [:]).subscribe()
        FakeEndpoint endpoint = endpoints[0]
        endpoint.acknowledge()
        def victim = new AtomicReference<Subscription>()
        Thread canceller
        def cancelling = new CountDownLatch(1)
        // writing the variables of the subscribe message cancels the subscription on another thread
        Map<String, Object> variables = new LinkedHashMap<String, Object>([n: 1]) {
            @Override
            Set<Map.Entry<String, Object>> entrySet() {
                if (canceller == null) {
                    canceller = Thread.start {
                        cancelling.countDown()
                        victim.get().cancel()
                    }
                    cancelling.await()
                    // the cancellation completes now, unless it waits for the subscribe message
                    canceller.join(300)
                }
                return super.entrySet()
            }
        }

        when:
        subscriptions << transport.executeSubscription(new GraphQLClientRequest("subscription { victim }", null, variables, Map.of()), [:])
                .doOnSubscribe { victim.set(it) }
                .subscribe()
        canceller.join(5000)

        then: "the service never starts an operation the client discarded: either it is never subscribed, or it is completed after its subscribe message"
        String victimId = String.valueOf(Long.parseLong(endpoint.subscribed().first().id as String) + 1)
        def frames = endpoint.sent.findAll { it.id == victimId }*.type
        frames == [] || frames == ["subscribe", "complete"]
        transport.operations.size() == 1

        cleanup:
        transport.close()
    }

    void "a subscription cancelled after a reconnect is completed on the replacement, though the dropped connection sends it late"() {
        given: "a long subscription keeps the replacement connection open"
        def transport = new WebSocketGraphQLClientTransport(client(), "/graphql-ws", jsonMapper, Duration.ofSeconds(10),
                { Mono.empty() }, null, 1, Duration.ofMillis(10))
        subscriptions << transport.executeSubscription(request("long"), [:]).subscribe()
        def victim = transport.executeSubscription(request("victim"), [:]).subscribe()
        endpoints[0].acknowledge()
        def dropped = transport.connections.values().first()
        def active = transport.operations.values().find { it.request.document() == "subscription { victim }" }

        when: "the connection drops, and the replacement subscribes both again"
        endpoints[0].listener.onClose(CloseReason.GOING_AWAY)
        new PollingConditions(timeout: 5).eventually {
            assert endpoints.size() == 2
            // the first of them opens the replacement, which the other joins afterwards
            assert transport.connections.values()*.operations*.size() == [2]
        }
        endpoints[1].acknowledge()

        and: "the dropped connection sends the subscription late, then the subscription is cancelled"
        dropped.sendSubscribe(active)
        victim.dispose()

        then: "the replacement completes it, so the service ends the operation"
        String victimId = active.id
        endpoints[1].sent.findAll { it.id == victimId }*.type == ["subscribe", "complete"]
        endpoints[0].sent.findAll { it.id == victimId }*.type == ["subscribe"]

        cleanup:
        transport.close()
    }

    void "a subscription whose subscribe message cannot be written fails alone, and the others on the connection go on"() {
        given:
        def transport = transport()
        def events = new CopyOnWriteArrayList()
        def goodErrors = new CopyOnWriteArrayList<Throwable>()
        def badErrors = new CopyOnWriteArrayList<Throwable>()
        def lateErrors = new CopyOnWriteArrayList<Throwable>()
        subscriptions << transport.executeSubscription(request("good"), [:]).subscribe({ events << it }, { goodErrors << it })
        subscriptions << transport.executeSubscription(new GraphQLClientRequest("subscription { bad }", null,
                [value: new Unserializable()], Map.of()), [:]).subscribe({ }, { badErrors << it })
        FakeEndpoint endpoint = endpoints[0]

        when: "the connection is acknowledged, which sends both"
        endpoint.acknowledge()

        then: "only the subscription that cannot be written fails"
        badErrors.size() == 1
        goodErrors.isEmpty()
        endpoint.subscribed().collect { it.payload.query } == ["subscription { good }"]
        endpoint.closedWith == null
        transport.operations.size() == 1

        when: "another subscription that cannot be written joins the acknowledged connection"
        subscriptions << transport.executeSubscription(new GraphQLClientRequest("subscription { late }", null,
                [value: new Unserializable()], Map.of()), [:]).subscribe({ }, { lateErrors << it })
        endpoint.listener.onMessage('{"type":"next","id":"' + endpoint.subscribed().first().id + '","payload":{"data":{"good":1}}}')

        then: "it fails alone too, and the first subscription still gets its events on the one connection"
        lateErrors.size() == 1
        goodErrors.isEmpty()
        events.size() == 1
        endpoints.size() == 1
        endpoint.closedWith == null
        transport.connections.size() == 1

        cleanup:
        transport.close()
    }

    void "a reconnection resolves the headers and the connection_init payload again"() {
        given: "headers and a payload that change, as a refreshed token does"
        def tokens = new java.util.concurrent.atomic.AtomicInteger()
        def payloads = new java.util.concurrent.atomic.AtomicInteger()
        def transport = new WebSocketGraphQLClientTransport(client(), "/graphql-ws", jsonMapper, Duration.ofSeconds(10),
                { Mono.fromCallable { [token: "init-" + payloads.incrementAndGet()] as Map<String, Object> } }, null, 1, Duration.ofMillis(10))
        Supplier<Publisher<Map<String, String>>> headers = { Mono.fromCallable { [Authorization: "Bearer " + tokens.incrementAndGet()] } }
        subscriptions << transport.executeSubscription(request("a"), headers).subscribe()
        endpoints[0].acknowledge()
        String id = endpoints[0].subscribed().first().id

        when: "the connection drops"
        endpoints[0].listener.onClose(CloseReason.GOING_AWAY)
        new PollingConditions(timeout: 5).eventually { assert endpoints.size() == 2 }
        endpoints[1].acknowledge()

        then: "the new connection is opened with the current headers and payload"
        upgradeHeaders*.get("Authorization") == ["Bearer 1", "Bearer 2"]
        endpoints*.init().collect { it.payload.token } == ["init-1", "init-2"]

        and: "it subscribes the subscription again"
        endpoints[1].subscribed()*.id == [id]
        transport.connections.size() == 1

        cleanup:
        transport.close()
    }

    void "a service that acknowledges each connection and closes it again spends the reconnect attempts"() {
        given:
        def transport = new WebSocketGraphQLClientTransport(client(), "/graphql-ws", jsonMapper, Duration.ofSeconds(10),
                { Mono.empty() }, null, 2, Duration.ofMillis(10))
        def errors = new CopyOnWriteArrayList<Throwable>()
        subscriptions << transport.executeSubscription(request("a"), [:]).subscribe({ }, { errors << it })

        when:
        3.times { connection ->
            new PollingConditions(timeout: 5).eventually { assert endpoints.size() == connection + 1 }
            endpoints[connection].acknowledge()
            endpoints[connection].listener.onClose(CloseReason.INTERNAL_ERROR)
        }

        then:
        new PollingConditions(timeout: 5).eventually { assert errors.size() == 1 }
        errors[0].message.startsWith("The GraphQL service closed the WebSocket connection: 1011")
        endpoints.size() == 3

        cleanup:
        transport.close()
    }

    @Unroll
    void "a connection that carried a message gives the reconnect attempts back: #message"() {
        given:
        def transport = new WebSocketGraphQLClientTransport(client(), "/graphql-ws", jsonMapper, Duration.ofSeconds(10),
                { Mono.empty() }, null, 1, Duration.ofMillis(10))
        def errors = new CopyOnWriteArrayList<Throwable>()
        subscriptions << transport.executeSubscription(request("a"), [:]).subscribe({ }, { errors << it })

        when:
        3.times { connection ->
            new PollingConditions(timeout: 5).eventually { assert endpoints.size() == connection + 1 }
            endpoints[connection].acknowledge()
            endpoints[connection].listener.onMessage(message)
            endpoints[connection].listener.onClose(CloseReason.INTERNAL_ERROR)
        }

        then:
        new PollingConditions(timeout: 5).eventually { assert endpoints.size() == 4 }
        errors.empty

        cleanup:
        transport.close()

        where:
        message << ['{"type":"next","id":"1","payload":{"data":{"a":1}}}', '{"type":"pong"}', '{"type":"ping"}']
    }

    @Unroll
    void "the delay of reconnect attempt #attempt from #initial grows to #longest at most"() {
        expect:
        WebSocketGraphQLClientTransport.reconnectDelayMillis(initial, attempt, 0) == longest.intdiv(2)
        WebSocketGraphQLClientTransport.reconnectDelayMillis(initial, attempt, 1) == longest

        where:
        initial                 | attempt | longest
        Duration.ofSeconds(1)   | 1       | 1000
        Duration.ofSeconds(1)   | 2       | 2000
        Duration.ofSeconds(1)   | 5       | 16000
        Duration.ofSeconds(1)   | 6       | 30000
        Duration.ofSeconds(1)   | 1000    | 30000
        Duration.ofMinutes(1)   | 1       | 60000
        Duration.ofMinutes(1)   | 3       | 60000
    }

    void "subscriptions whose headers differ once they reconnect go on connections of their own"() {
        given:
        def generation = new java.util.concurrent.atomic.AtomicInteger()
        def transport = new WebSocketGraphQLClientTransport(client(), "/graphql-ws", jsonMapper, Duration.ofSeconds(10),
                { Mono.empty() }, null, 1, Duration.ofMillis(10))
        Supplier<Publisher<Map<String, String>>> refreshed = { Mono.just([Authorization: "Bearer " + generation.get()]) }
        Supplier<Publisher<Map<String, String>>> fixed = { Mono.just([Authorization: "Bearer 0"]) }
        subscriptions << transport.executeSubscription(request("refreshed"), refreshed).subscribe()
        subscriptions << transport.executeSubscription(request("fixed"), fixed).subscribe()
        endpoints[0].acknowledge()

        when: "one token is refreshed, then the shared connection drops"
        generation.set(1)
        endpoints[0].listener.onClose(CloseReason.GOING_AWAY)
        new PollingConditions(timeout: 5).eventually { assert endpoints.size() == 3 }
        endpoints[1..2]*.acknowledge()

        then: "each reconnects with its own headers"
        upgradeHeaders*.get("Authorization").toSorted() == ["Bearer 0", "Bearer 0", "Bearer 1"]
        endpoints[1..2].collectEntries { [(upgradeHeaders[endpoints.indexOf(it)].Authorization):
                                                  it.subscribed().collect { it.payload.query }] } ==
                ["Bearer 0": ["subscription { fixed }"], "Bearer 1": ["subscription { refreshed }"]]

        cleanup:
        transport.close()
    }

    void "the subscriptions of a dropped connection resolve their own headers again, though a connection was opened with their former ones meanwhile"() {
        given:
        def generation = new AtomicInteger()
        def transport = new WebSocketGraphQLClientTransport(client(), "/graphql-ws", jsonMapper, Duration.ofSeconds(10),
                { Mono.empty() }, null, 1, Duration.ofMillis(10))
        Supplier<Publisher<Map<String, String>>> refreshed = { Mono.just([Authorization: "Bearer " + generation.get()]) }
        Supplier<Publisher<Map<String, String>>> failing = {
            generation.get() == 0 ? Mono.just([Authorization: "Bearer 0"]) : Mono.error(new IllegalStateException("no headers"))
        }
        def failingErrors = new CopyOnWriteArrayList<Throwable>()
        subscriptions << transport.executeSubscription(request("refreshed"), refreshed).subscribe()
        subscriptions << transport.executeSubscription(request("failing"), failing).subscribe({ }, { failingErrors << it })
        endpoints[0].acknowledge()
        // while the connection closes, another subscription opens a connection with the former headers
        endpoints[0].onClose = {
            subscriptions << transport.executeSubscription(request("other"), ["Authorization": "Bearer 0"]).subscribe()
        }

        when: "the headers change, then the connection drops"
        generation.set(1)
        endpoints[0].listener.onClose(CloseReason.GOING_AWAY)
        new PollingConditions(timeout: 5).eventually { assert endpoints.size() == 3 }
        endpoints[1..2]*.acknowledge()

        then: "the connection opened with the former headers carries only the subscription that opened it"
        upgradeHeaders*.get("Authorization") == ["Bearer 0", "Bearer 0", "Bearer 1"]
        endpoints[1].subscribed().collect { it.payload.query } == ["subscription { other }"]

        and: "the subscription whose headers changed goes on a connection opened with its current ones"
        endpoints[2].subscribed().collect { it.payload.query } == ["subscription { refreshed }"]

        and: "the subscription whose headers cannot be resolved fails alone"
        failingErrors*.message == ["no headers"]
        transport.operations.size() == 2
        transport.connections.size() == 2

        cleanup:
        transport.close()
    }

    void "with no reconnect attempts, a subscription whose headers changed opens no connection, though one was opened with its former ones meanwhile"() {
        given:
        def generation = new AtomicInteger()
        def transport = new WebSocketGraphQLClientTransport(client(), "/graphql-ws", jsonMapper, Duration.ofSeconds(10),
                { Mono.empty() }, null, 0, Duration.ofMillis(10))
        Supplier<Publisher<Map<String, String>>> refreshed = { Mono.just([Authorization: "Bearer " + generation.get()]) }
        def refreshedErrors = new CopyOnWriteArrayList<Throwable>()
        subscriptions << transport.executeSubscription(request("refreshed"), refreshed).subscribe({ }, { refreshedErrors << it })
        endpoints[0].acknowledge()
        // while the connection closes, another subscription opens a connection with the former headers
        endpoints[0].onClose = {
            subscriptions << transport.executeSubscription(request("other"), ["Authorization": "Bearer 0"]).subscribe()
        }

        when: "the headers change, then the connection drops"
        generation.set(1)
        endpoints[0].listener.onClose(CloseReason.GOING_AWAY)

        then: "the subscription whose headers changed fails, as no reconnect attempt is left"
        new PollingConditions(timeout: 5).eventually { assert refreshedErrors.size() == 1 }

        when:
        endpoints[1].acknowledge()

        then: "only the connection of the other subscription is open, and it carries only that one"
        endpoints.size() == 2
        upgradeHeaders*.get("Authorization") == ["Bearer 0", "Bearer 0"]
        endpoints[1].subscribed().collect { it.payload.query } == ["subscription { other }"]
        transport.operations.size() == 1
        transport.connections.size() == 1

        cleanup:
        transport.close()
    }

    void "each subscription reconnects once its own headers are resolved, though those of another are still pending, and are cancelled"() {
        given:
        def transport = new WebSocketGraphQLClientTransport(client(), "/graphql-ws", jsonMapper, Duration.ofSeconds(10),
                { Mono.empty() }, null, 1, Duration.ofMillis(10))
        def pending = new CountDownLatch(1)
        def pendingCancelled = new CountDownLatch(1)
        Sinks.One<Map<String, String>> gate = Sinks.one()
        // the headers of the slow subscription are resolved at once, then never again
        def slowCalls = new AtomicInteger()
        Supplier<Publisher<Map<String, String>>> slow = {
            slowCalls.incrementAndGet() == 1 ? Mono.just([Authorization: "Bearer 0"]) : Mono.<Map<String, String>> never()
                    .doOnSubscribe { pending.countDown() }
                    .doOnCancel { pendingCancelled.countDown() }
        }
        Supplier<Publisher<Map<String, String>>> fast = { Mono.just([Authorization: "Bearer 0"]) }
        // the headers of the gated subscription are resolved again once the gate opens
        def gatedCalls = new AtomicInteger()
        Supplier<Publisher<Map<String, String>>> gated = {
            gatedCalls.incrementAndGet() == 1 ? Mono.just([Authorization: "Bearer 0"]) : gate.asMono()
        }
        def slowSubscription = transport.executeSubscription(request("slow"), slow).subscribe()
        subscriptions << transport.executeSubscription(request("fast"), fast).subscribe()
        subscriptions << transport.executeSubscription(request("gated"), gated).subscribe()
        endpoints[0].acknowledge()

        when: "the connection drops"
        endpoints[0].listener.onClose(CloseReason.GOING_AWAY)
        pending.await(5, TimeUnit.SECONDS)
        new PollingConditions(timeout: 5).eventually { assert endpoints.size() == 2 }
        endpoints[1].acknowledge()

        then: "the subscription whose headers are resolved reconnects, while the headers of the others are pending"
        endpoints[1].subscribed().collect { it.payload.query } == ["subscription { fast }"]

        when: "the slow subscription is cancelled while its headers are pending, then the headers of the gated one are resolved"
        slowSubscription.dispose()
        gate.tryEmitValue([Authorization: "Bearer 0"])
        // the reconnection resolves the headers of the gated subscription on its own thread
        new PollingConditions(timeout: 5).eventually { assert endpoints[1].subscribed().size() == 2 }

        then: "the gated subscription reconnects too, on the connection of the same headers"
        endpoints.size() == 2
        endpoints[1].subscribed().collect { it.payload.query } == ["subscription { fast }", "subscription { gated }"]

        and: "the pending resolution is cancelled, and nothing is left of the cancelled subscription"
        pendingCancelled.await(5, TimeUnit.SECONDS)
        transport.operations.size() == 2
        transport.connections.size() == 1

        cleanup:
        transport.close()
    }

    void "a subscription cancelled while it is moved to the connection it reconnects on leaves nothing on that connection"() {
        given:
        def victim = new AtomicReference<Disposable>()
        Thread canceller = null
        // a value of the payload of the reconnection: looking up the connection of the payload, as the
        // subscription is moved to it, cancels the subscription on another thread
        Map<String, Object> value = new LinkedHashMap<String, Object>([n: 1]) {
            @Override
            int hashCode() {
                if (canceller == null) {
                    canceller = Thread.start { victim.get().dispose() }
                    // until the cancellation completes, or waits for the move
                    while (canceller.state != Thread.State.TERMINATED && canceller.state != Thread.State.BLOCKED
                            && canceller.state != Thread.State.WAITING) {
                        Thread.onSpinWait()
                    }
                }
                return super.hashCode()
            }
        }
        def payloads = new AtomicInteger()
        def transport = new WebSocketGraphQLClientTransport(client(), "/graphql-ws", jsonMapper, Duration.ofSeconds(10),
                { Mono.just(payloads.incrementAndGet() == 1 ? [token: "a"] : [token: "a", value: value]) as Publisher<Map<String, Object>> },
                null, 1, Duration.ofMillis(10))
        victim.set(transport.executeSubscription(request("victim"), [:]).subscribe())
        endpoints[0].acknowledge()

        when: "the connection drops, and the subscription is cancelled as it is moved to the connection it reconnects on"
        endpoints[0].listener.onClose(CloseReason.GOING_AWAY)
        new PollingConditions(timeout: 5).eventually { assert canceller != null }
        canceller.join(5000)

        then: "the cancellation happened during the move"
        !canceller.alive
        payloads.get() == 2

        and: "no connection is kept open for the cancelled subscription"
        transport.operations.isEmpty()
        transport.connections.isEmpty()
        endpoints.size() == 1 || endpoints[1].closedWith == CloseReason.NORMAL

        cleanup:
        transport.close()
    }

    @Unroll
    void "a reconnection that cannot open its connection fails its subscription, and a later one opens another: #failure.class.simpleName"() {
        given:
        def transport = reconnecting({ Mono.empty() })
        def errors = new CopyOnWriteArrayList<Throwable>()
        subscriptions << transport.executeSubscription(request("a"), [:]).subscribe({ }, { errors << it })
        endpoints[0].acknowledge()

        when: "the connection drops, and the next one fails as it is opened"
        onConnect = { throw failure }
        endpoints[0].listener.onClose(CloseReason.GOING_AWAY)

        then:
        new PollingConditions(timeout: 3).eventually { assert errors.size() == 1 }
        failure in causes(errors[0])
        transport.operations.isEmpty()

        when:
        subscriptions << transport.executeSubscription(request("b"), [:]).subscribe()

        then:
        endpoints.size() == 2

        when:
        endpoints[1].acknowledge()

        then:
        endpoints[1].subscribed().collect { it.payload.query } == ["subscription { b }"]

        cleanup:
        transport.close()

        where:
        failure << FAILURES
    }

    @Unroll
    void "a subscription that waits for a connection another one fails to open ends: #failure.class.simpleName"() {
        given:
        def transport = transport()
        def errors = new CopyOnWriteArrayList<Throwable>()

        when: "it subscribes while the other opens the connection"
        onConnect = {
            subscriptions << transport.executeSubscription(request("b"), [:]).subscribe({ }, { errors << it })
            throw failure
        }
        subscriptions << transport.executeSubscription(request("a"), [:]).subscribe({ }, { errors << it })

        then:
        errors.size() == 2
        errors.every { failure in causes(it) }
        transport.connections.isEmpty()

        cleanup:
        transport.close()

        where:
        failure << FAILURES
    }

    @Unroll
    void "a subscription fails when its reconnection cannot resolve its #what: #failure.class.simpleName, #how"() {
        given:
        def calls = new AtomicInteger()
        Supplier<Publisher<?>> changing = {
            if (calls.incrementAndGet() == 1) {
                return Mono.empty()
            }
            if (how == "thrown") {
                throw failure
            }
            Mono.error(failure)
        }
        def transport = reconnecting(what == "payload" ? changing : { Mono.empty() } as Supplier)
        Supplier<Publisher<Map<String, String>>> headers = what == "headers" ? changing : { Mono.empty() } as Supplier
        def errors = new CopyOnWriteArrayList<Throwable>()
        subscriptions << transport.executeSubscription(request("a"), headers).subscribe({ }, { errors << it })
        endpoints[0].acknowledge()

        when:
        endpoints[0].listener.onClose(CloseReason.GOING_AWAY)

        then:
        new PollingConditions(timeout: 3).eventually { assert errors.size() == 1 }
        failure in causes(errors[0])
        transport.operations.isEmpty()

        cleanup:
        transport.close()

        where:
        [what, failure, how] << [["headers", "payload"], FAILURES, ["thrown", "signalled"]].combinations()
    }

    void "a subscription fails when a type throws an error as the payload that opens its connection is written"() {
        given: "a connection that opens on a thread of its own"
        def transport = new WebSocketGraphQLClientTransport(Stub(WebSocketClient) {
            connect(GraphQLWsClientEndpoint, _ as MutableHttpRequest) >> {
                (Publisher) Mono.just(new FakeEndpoint(jsonMapper)).publishOn(Schedulers.boundedElastic())
            }
        }, "/graphql-ws", jsonMapper, Duration.ofSeconds(10), { Mono.just([token: new FailingClient.Unwritable()] as Map<String, Object>) })
        def errors = new CopyOnWriteArrayList<Throwable>()

        when:
        subscriptions << transport.executeSubscription(request("a"), [:]).subscribe({ }, { errors << it })

        then:
        new PollingConditions(timeout: 3).eventually { assert errors.size() == 1 }
        causes(errors[0]).any { it instanceof NoClassDefFoundError }

        cleanup:
        transport.close()
    }

    void "a subscription whose variables throw an error as they are written fails alone"() {
        given:
        def transport = transport()
        def errors = new CopyOnWriteArrayList<Throwable>()
        subscriptions << transport.executeSubscription(
                new GraphQLClientRequest("subscription { a }", null, [input: new FailingClient.Unwritable()], Map.of()), [:])
                .subscribe({ }, { errors << it })
        subscriptions << transport.executeSubscription(request("b"), [:]).subscribe({ }, { errors << it })

        when:
        endpoints[0].acknowledge()

        then:
        errors.size() == 1
        causes(errors[0]).any { it instanceof NoClassDefFoundError }
        endpoints[0].subscribed().collect { it.payload.query } == ["subscription { b }"]

        cleanup:
        transport.close()
    }

    @Unroll
    void "every subscription is told that #what, though the callback of one throws a #failure.class.simpleName"() {
        given:
        def transport = transport()
        def told = new CopyOnWriteArrayList<String>()
        ["a", "b", "c"].each { name ->
            subscriptions << transport.executeSubscription(request(name), [:]).subscribe({ }, {
                told << name
                throw failure
            })
        }
        endpoints[0].acknowledge()

        when:
        end(transport, endpoints[0])

        then:
        told.toSorted() == ["a", "b", "c"]

        cleanup:
        transport.close()

        where:
        [[what, end], failure] << [
                [["the connection dropped", { opened, endpoint -> endpoint.listener.onClose(CloseReason.GOING_AWAY) }],
                 ["the transport closed", { opened, endpoint -> opened.close() }]],
                FAILURES
        ].combinations()
    }

    void "a subscriber that throws an error on an event is completed at the service, and the others go on"() {
        given:
        def transport = transport()
        def events = new CopyOnWriteArrayList<String>()
        subscriptions << transport.executeSubscription(request("a"), [:]).subscribe({ throw new NoClassDefFoundError("example/Missing") })
        subscriptions << transport.executeSubscription(request("b"), [:]).subscribe({ events << it.get("data").get("n").intValue })
        FakeEndpoint endpoint = endpoints[0]
        endpoint.acknowledge()
        def (first, second) = endpoint.subscribed()*.id

        when:
        endpoint.listener.onMessage('{"type":"next","id":"' + first + '","payload":{"data":{"n":1}}}')
        endpoint.listener.onMessage('{"type":"next","id":"' + second + '","payload":{"data":{"n":2}}}')

        then:
        events == [2]
        endpoint.sent.findAll { it.type == "complete" }*.id == [first]
        transport.operations.keySet() == [second] as Set

        cleanup:
        transport.close()
    }

    void "a subscription ends though its connection cannot be closed"() {
        given:
        def transport = transport()
        def errors = new CopyOnWriteArrayList<Throwable>()
        subscriptions << transport.executeSubscription(request("a"), [:]).subscribe({ }, { errors << it })
        endpoints[0].acknowledge()

        when:
        endpoints[0].onClose = { throw new IllegalArgumentException("status code") }
        endpoints[0].listener.onClose(CloseReason.GOING_AWAY)

        then:
        errors*.message == ["The GraphQL service closed the WebSocket connection: 1001 Going Away"]

        cleanup:
        transport.close()
    }

    void "a message that the session refuses fails its stage, rather than being thrown"() {
        given:
        def endpoint = new GraphQLWsClientEndpoint() {
            @Override
            void close() {
            }
        }
        endpoint.onOpen(Stub(WebSocketSession) {
            isOpen() >> true
            sendAsync(_) >> { throw new WebSocketSessionException("closed meanwhile") }
        })

        expect:
        endpoint.send("{}").isCompletedExceptionally()
    }

    @Unroll
    void "a message that is not one of the protocol ends the subscriptions with an error that describes it: #message"() {
        given:
        def transport = transport()
        def errors = new CopyOnWriteArrayList<Throwable>()
        subscriptions << transport.executeSubscription(request("a"), [:]).subscribe({ }, { errors << it })
        endpoints[0].acknowledge()

        when:
        endpoints[0].listener.onMessage(message)

        then:
        errors*.message == ["The GraphQL service sent " + error]
        causes(errors[0]).every { !it.message.contains("sample") }
        endpoints[0].closedWith.code == 4400
        endpoints[0].closedWith.reason == reason

        cleanup:
        transport.close()

        where:
        message                                         | reason               | error
        'sample'                                        | "Invalid message"    | "a message that is not JSON"
        '{"type":"next","id":"1","payload":sample}'     | "Invalid message"    | "a message that is not JSON"
        '{"type":"next","id":"1","payload":{"a":"sample' | "Invalid message"    | "a message that is not JSON"
        ''                                              | "Invalid message"    | "a message that is not JSON"
        '{"type":"sample","id":"1","payload":"sample"}' | "Unexpected message" | "an unexpected message: its type is not one of the graphql-transport-ws protocol"
        '{"id":"1","payload":"sample"}'                 | "Unexpected message" | "an unexpected message: its type is not one of the graphql-transport-ws protocol"
        '["sample"]'                                    | "Unexpected message" | "an unexpected message: its type is not one of the graphql-transport-ws protocol"
        'null'                                          | "Unexpected message" | "an unexpected message: its type is not one of the graphql-transport-ws protocol"
    }

    void "a service that closes the connection without a status ends its subscriptions"() {
        given: "a service that acknowledges the connection, then closes it with an empty close frame"
        ServerSocket service = new ServerSocket(0)
        Thread.startVirtualThread {
            service.accept().withStreams { input, output ->
                String handshake = ""
                while (!handshake.endsWith("\r\n\r\n")) {
                    int next = input.read()
                    if (next == -1) {
                        return
                    }
                    handshake += (char) next
                }
                String key = (handshake =~ /(?i)sec-websocket-key: (.*)\r\n/)[0][1]
                String accept = Base64.encoder.encodeToString(MessageDigest.getInstance("SHA-1")
                        .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").bytes))
                output << ("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                        + "Sec-WebSocket-Accept: $accept\r\nSec-WebSocket-Protocol: graphql-transport-ws\r\n\r\n")
                byte[] ack = '{"type":"connection_ack"}'.bytes
                output.write([0x81, ack.length] as byte[])
                output.write(ack)
                output.write([0x88, 0] as byte[])
                output.flush()
                // until the client closes the connection
                input.readAllBytes()
            }
        }
        HttpClient client = context.createBean(HttpClient, new URL("http://localhost:${service.localPort}"))
        def transport = new WebSocketGraphQLClientTransport((WebSocketClient) client, "/graphql-ws", jsonMapper, Duration.ofSeconds(10), { Mono.empty() })
        def errors = new CopyOnWriteArrayList<Throwable>()

        when:
        subscriptions << transport.executeSubscription(request("a"), [:]).subscribe({ }, { errors << it })

        then:
        new PollingConditions(timeout: 3).eventually { assert errors.size() == 1 }
        errors[0].message.startsWith("The GraphQL service closed the WebSocket connection: ")

        cleanup:
        transport.close()
        client?.close()
        service?.close()
    }

    void "a subscription fails when the service never answers the request that opens its connection"() {
        given: "a service that accepts connections, and sends nothing"
        ServerSocket service = new ServerSocket(0)
        def closed = new CountDownLatch(1)
        Thread.startVirtualThread {
            service.accept().withStreams { input, output ->
                input.readAllBytes()
                closed.countDown()
            }
        }
        HttpClient client = context.createBean(HttpClient, new URL("http://localhost:${service.localPort}"))
        def transport = new WebSocketGraphQLClientTransport((WebSocketClient) client, "/graphql-ws", jsonMapper, Duration.ofMillis(300), { Mono.empty() })

        when:
        transport.executeSubscription(request("a"), [:]).blockLast(Duration.ofSeconds(5))

        then:
        IllegalStateException e = thrown()
        e.message == "The GraphQL service did not open the WebSocket connection within 300ms"

        and: "the client closes the connection that it gave up on"
        closed.await(5, TimeUnit.SECONDS)

        cleanup:
        transport.close()
        client?.close()
        service?.close()
    }

    void "a connection that does not open in time is given up, and closed if it opens later"() {
        given: "a client that opens the connection whether or not it is cancelled"
        def opened = new AtomicReference<org.reactivestreams.Subscriber>()
        def cancelled = new AtomicInteger()
        WebSocketClient client = Stub(WebSocketClient) {
            connect(GraphQLWsClientEndpoint, _ as MutableHttpRequest) >> {
                (Publisher) { subscriber ->
                    subscriber.onSubscribe(new Subscription() {
                        @Override
                        void request(long n) {
                            opened.set(subscriber)
                        }

                        @Override
                        void cancel() {
                            cancelled.incrementAndGet()
                        }
                    })
                }
            }
        }
        def transport = new WebSocketGraphQLClientTransport(client, "/graphql-ws", jsonMapper, Duration.ofMillis(300), { Mono.empty() })
        def errors = new CopyOnWriteArrayList<Throwable>()
        def endpoint = new FakeEndpoint(jsonMapper)

        when:
        2.times { subscriptions << transport.executeSubscription(request("s" + it), [:]).subscribe({ }, { errors << it }) }

        then: "every subscription that waits for the connection fails"
        new PollingConditions(timeout: 3).eventually { assert errors.size() == 2 }
        errors*.message.unique() == ["The GraphQL service did not open the WebSocket connection within 300ms"]
        cancelled.get() == 1

        when:
        opened.get().onNext(endpoint)

        then: "the connection is not used"
        endpoint.closedWith != null
        endpoint.sent.empty
        transport.connections.isEmpty()
        transport.operations.isEmpty()

        cleanup:
        transport.close()
    }

    void "a connection that does not open in time is opened again while reconnect attempts are left"() {
        given: "a service that opens and acknowledges the connection the second time, or never"
        def attempts = new AtomicInteger()
        def endpoint = new FakeEndpoint(jsonMapper)
        endpoint.acknowledging = true
        WebSocketClient client = Stub(WebSocketClient) {
            connect(GraphQLWsClientEndpoint, _ as MutableHttpRequest) >> {
                (Publisher) (attempts.incrementAndGet() == answered ? Mono.just(endpoint) : Mono.never())
            }
        }
        def transport = new WebSocketGraphQLClientTransport(client, "/graphql-ws", jsonMapper, Duration.ofMillis(200), { Mono.empty() },
            null, 1, Duration.ofMillis(10))
        def errors = new CopyOnWriteArrayList<Throwable>()

        when:
        subscriptions << transport.executeSubscription(request("a"), [:]).subscribe({ }, { errors << it })

        then:
        new PollingConditions(timeout: 3).eventually {
            assert endpoint.subscribed().size() == 1 || errors.size() == 1
        }
        attempts.get() == 2
        endpoint.subscribed().size() == (answered == 2 ? 1 : 0)
        errors*.message == (answered == 2 ? [] : ["The GraphQL service did not open the WebSocket connection within 200ms"])

        cleanup:
        transport.close()

        where:
        answered << [2, 3]
    }

    void "a connection that the service opens but does not acknowledge in time fails, with no reconnection"() {
        given:
        def transport = new WebSocketGraphQLClientTransport(client(), "/graphql-ws", jsonMapper, Duration.ofMillis(50), { Mono.empty() },
            null, 1, Duration.ofMillis(10))
        def errors = new CopyOnWriteArrayList<Throwable>()

        when:
        subscriptions << transport.executeSubscription(request("a"), [:]).subscribe({ }, { errors << it })

        then:
        new PollingConditions(timeout: 3).eventually { assert errors.size() == 1 }
        errors[0].message == "The GraphQL service did not acknowledge the WebSocket connection within 50ms"
        endpoints.size() == 1
        endpoints[0].closedWith.code == 4408

        cleanup:
        transport.close()
    }

    /**
     * A transport that reconnects once.
     */
    private WebSocketGraphQLClientTransport reconnecting(Supplier<Publisher<Map<String, Object>>> params) {
        new WebSocketGraphQLClientTransport(client(), "/graphql-ws", jsonMapper, Duration.ofSeconds(10), params, null, 1, Duration.ofMillis(10))
    }

    private static List<Throwable> causes(Throwable e) {
        List<Throwable> causes = []
        for (Throwable t = e; t != null && !causes.contains(t); t = t.cause) {
            causes << t
        }
        causes
    }

    /**
     * A value that the JSON mapper cannot write: it has no serialization introspection.
     */
    static class Unserializable {
    }

    static class FakeEndpoint extends GraphQLWsClientEndpoint {

        final JsonMapper jsonMapper
        final List<Map<String, Object>> sent = new CopyOnWriteArrayList<>()
        volatile Listener listener
        Runnable onFirstSubscribe
        // whether the service acknowledges a connection as soon as it receives its connection_init
        boolean acknowledging

        FakeEndpoint(JsonMapper jsonMapper) {
            this.jsonMapper = jsonMapper
        }

        @Override
        void listen(Listener listener) {
            this.listener = listener
        }

        @Override
        CompletableFuture<?> send(String message) {
            Map<String, Object> parsed = jsonMapper.readValue(message, Map)
            sent << parsed
            if (parsed.type == "connection_init" && acknowledging) {
                acknowledge()
            }
            if (parsed.type == "subscribe" && onFirstSubscribe != null) {
                Runnable action = onFirstSubscribe
                onFirstSubscribe = null
                action.run()
            }
            CompletableFuture.completedFuture(null)
        }

        volatile CloseReason closedWith
        volatile Runnable onClose

        @Override
        void close(CloseReason reason) {
            closedWith = reason
            Runnable action = onClose
            onClose = null
            action?.run()
        }

        @Override
        void close() {
        }

        void acknowledge() {
            listener.onMessage('{"type":"connection_ack"}')
        }

        Map<String, Object> init() {
            sent.find { it.type == "connection_init" }
        }

        List<Map<String, Object>> subscribed() {
            sent.findAll { it.type == "subscribe" }
        }
    }
}
