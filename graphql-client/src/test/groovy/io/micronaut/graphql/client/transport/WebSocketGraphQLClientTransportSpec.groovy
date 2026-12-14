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

import io.micronaut.http.MutableHttpRequest
import io.micronaut.json.JsonMapper
import io.micronaut.websocket.CloseReason
import io.micronaut.websocket.WebSocketClient
import org.reactivestreams.Publisher
import org.reactivestreams.Subscription
import reactor.core.Disposable
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Supplier

class WebSocketGraphQLClientTransportSpec extends Specification {

    @Shared
    @AutoCleanup
    io.micronaut.context.ApplicationContext context = io.micronaut.context.ApplicationContext.run()

    JsonMapper jsonMapper = context.getBean(JsonMapper)
    List<FakeEndpoint> endpoints = new CopyOnWriteArrayList<>()
    List<Map<String, String>> upgradeHeaders = new CopyOnWriteArrayList<>()
    List<Disposable> subscriptions = []

    def cleanup() {
        subscriptions*.dispose()
    }

    WebSocketClient client() {
        Stub(WebSocketClient) {
            connect(GraphQLWsClientEndpoint, _ as MutableHttpRequest) >> { Class type, MutableHttpRequest request ->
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
        new PollingConditions(timeout: 5).eventually { assert endpoints.size() == 2 }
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
            if (parsed.type == "subscribe" && onFirstSubscribe != null) {
                Runnable action = onFirstSubscribe
                onFirstSubscribe = null
                action.run()
            }
            CompletableFuture.completedFuture(null)
        }

        volatile CloseReason closedWith

        @Override
        void close(CloseReason reason) {
            closedWith = reason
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
