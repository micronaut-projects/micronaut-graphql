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
package io.micronaut.graphql.client.it

import io.micronaut.context.ApplicationContext
import io.micronaut.graphql.client.GraphQLClientException
import io.micronaut.runtime.server.EmbeddedServer
import reactor.core.publisher.BaseSubscriber
import reactor.core.publisher.Mono
import reactor.core.scheduler.Schedulers
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll
import spock.util.concurrent.PollingConditions

import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class GraphQLClientObserverSpec extends Specification {

    static final Duration TIMEOUT = Duration.ofSeconds(10)

    @Shared
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
        'spec.name'                                   : 'GraphQLClientObserverSpec',
        'graphql.client.max-buffered-events'          : 32,
        'graphql.client.web-socket-reconnect-attempts': 1,
        'graphql.client.web-socket-reconnect-delay'   : '50ms'])

    ObserverBeans.Recording recording = server.applicationContext.getBean(ObserverBeans.Recording)

    def setup() {
        recording.clear()
    }

    private <T> T client(Class<T> type) {
        server.applicationContext.getBean(type)
    }

    private void assertLog(List<String> expected) {
        new PollingConditions(timeout: 10).eventually {
            assert recording.log == expected
        }
    }

    @Unroll
    void "a #shape method is one call, from start to end"() {
        when:
        send(client(LibraryClient))

        then:
        assertLog(["1 start", "1 COMPLETED"])
        recording.calls.collect { [it.clientId(), it.operationName(), it.type()] } == [["/", name, type]]

        where:
        shape               | type           | name         | send
        "blocking"          | "query"        | null         | { LibraryClient c -> c.books() }
        "void"              | "query"        | null         | { LibraryClient c -> c.touch() }
        "Mono"              | "query"        | null         | { LibraryClient c -> c.booksMono().block(TIMEOUT) }
        "CompletableFuture" | "query"        | null         | { LibraryClient c -> c.booksAsync().get(10, TimeUnit.SECONDS) }
        "Flux"              | "query"        | "BookTitles" | { LibraryClient c -> c.titles().collectList().block(TIMEOUT) }
        "WebSocket Flux"    | "subscription" | null         | { LibraryClient c -> c.ticks(3).collectList().block(TIMEOUT) }
    }

    void "a call has the name of its operation, and each call of a retry is told apart"() {
        when:
        client(LibraryClient).bookById("1")

        then:
        recording.calls*.operationName() == ["BookById"]

        when:
        recording.clear()
        client(LibraryClient).booksMono().then(Mono.error(new IllegalStateException())).retry(1)
            .onErrorComplete().block(TIMEOUT)

        then:
        assertLog(["1 start", "1 COMPLETED", "2 start", "2 COMPLETED"])
    }

    @Unroll
    void "the errors of a response over #transport reach the observer, and fail a call whose method returns data"() {
        when:
        send(client(CannedClient), client(CannedClient.WebSocket))

        then:
        thrown(GraphQLClientException)
        assertLog(["1 start", "1 errors " + message, "1 FAILED GraphQLClientException"])

        where:
        transport   | message    | send
        "HTTP"      | "m"        | { CannedClient http, ws -> http.value("partial") }
        "WebSocket" | "Not valid" | { http, CannedClient.WebSocket ws -> ws.values("error").blockLast(TIMEOUT) }
    }

    void "a subscription over server-sent events that fails is a failed call"() {
        when:
        client(SseLibraryClient).failing().collectList().block(TIMEOUT)

        then:
        thrown(GraphQLClientException)
        recording.log.first() == "1 start"
        recording.log[1].startsWith("1 errors ")
        recording.log.last() == "1 FAILED GraphQLClientException"
        recording.log.size() == 3
    }

    void "a primitive method that gets null fails the call"() {
        when:
        client(CannedClient).count("null-value")

        then:
        thrown(IllegalStateException)
        assertLog(["1 start", "1 FAILED IllegalStateException"])
    }

    void "an observer reaches a client through a BeanProvider"() {
        given:
        EmbeddedServer reaching = ApplicationContext.run(EmbeddedServer, [
            'spec.name'      : 'GraphQLClientObserverSpec',
            'observer.client': 'provider'])
        LibraryClient library = reaching.applicationContext.getBean(LibraryClient)

        when:
        library.books()

        then:
        reaching.applicationContext.getBean(ObserverBeans.Reaching).reached != null

        cleanup:
        reaching?.close()
    }

    void "a method that returns the response completes, with errors"() {
        when:
        client(CannedClient).response("partial")

        then:
        assertLog(["1 start", "1 errors m", "1 COMPLETED"])
    }

    void "each error of a deferred operation is given once, with the payload that brings it"() {
        when:
        client(CannedClient).deferredResponses("defer-sse-errors").collectList().block(TIMEOUT)

        then:
        assertLog(["1 start", "1 errors first", "1 errors late", "1 COMPLETED"])
    }

    @Unroll
    void "a subscriber that takes the first item over #transport cancels the call"() {
        when:
        take(client(LibraryClient), client(SseLibraryClient), client(CannedClient.Sse))

        then:
        assertLog(["1 start", "1 CANCELLED"])

        where:
        transport            | take
        "HTTP"               | { LibraryClient c, sse, quiet -> c.titles().take(1).blockLast(TIMEOUT) }
        "WebSocket"          | { LibraryClient c, sse, quiet -> c.ticks(100).take(1).blockLast(TIMEOUT) }
        "server-sent events" | { c, sse, CannedClient.Sse quiet -> quiet.values("endless-events").take(1).blockLast(TIMEOUT) }
    }

    void "a cancelled future cancels the call"() {
        when:
        CompletableFuture<?> future = client(CannedClient).deferredStage("defer-sse-quiet").toCompletableFuture()
        future.cancel(true)

        then:
        assertLog(["1 start", "1 CANCELLED"])
    }

    void "a WebSocket reconnection is part of the same call, which fails once the attempts are spent"() {
        given:
        CannedWebSocket webSocket = server.applicationContext.getBean(CannedWebSocket)

        when:
        webSocket.resetTracking(1)
        client(CannedClient.WebSocket).values("reconnect").collectList().block(TIMEOUT)

        then:
        assertLog(["1 start", "1 COMPLETED"])

        when:
        recording.clear()
        webSocket.resetTracking(10)
        client(CannedClient.WebSocket).values("reconnect").collectList().block(TIMEOUT)

        then:
        Exception e = thrown()
        assertLog(["1 start", "1 FAILED " + e.class.simpleName])
    }

    void "a slow subscriber still gets the overflow error, which fails the call"() {
        given:
        def failure = new CompletableFuture<Throwable>()
        def subscriber = new BaseSubscriber<Integer>() {
            @Override
            protected void hookOnSubscribe(org.reactivestreams.Subscription subscription) {
                subscription.request(1)
            }

            @Override
            protected void hookOnError(Throwable throwable) {
                failure.complete(throwable)
            }
        }
        def recorder = server.applicationContext.getBean(SubscriptionRecorder)
        recorder.signals.clear()

        when:
        client(SchemalessClient).burst(1000).subscribe(subscriber)

        then:
        new PollingConditions(timeout: 10).eventually {
            assert recorder.signals.size() == 1
        }
        recording.log == ["1 start"]

        when:
        subscriber.request(Long.MAX_VALUE)

        then:
        failure.get(10, TimeUnit.SECONDS) instanceof IllegalStateException
        assertLog(["1 start", "1 FAILED IllegalStateException"])
    }

    void "a blocking method that fails on an event loop is no call"() {
        when:
        Mono.fromCallable { client(LibraryClient).books() }.subscribeOn(Schedulers.parallel()).block(TIMEOUT)

        then:
        thrown(IllegalStateException)
        recording.log.empty
    }

    void "a persisted query that is sent again is one call, without the refusal"() {
        given:
        EmbeddedServer persisting = ApplicationContext.run(EmbeddedServer, [
            'spec.name'                               : 'GraphQLClientObserverSpec',
            'graphql.client.automatic-persisted-queries': true])
        ObserverBeans.Recording calls = persisting.applicationContext.getBean(ObserverBeans.Recording)
        CannedApi api = persisting.applicationContext.getBean(CannedApi)

        when:
        String value = persisting.applicationContext.getBean(CannedClient).value("apq-code-only")

        then:
        value == "registered"
        api.apqLog == ["POST hash only", "POST with document"]
        calls.log == ["1 start", "1 COMPLETED"]

        cleanup:
        persisting?.close()
    }
}
