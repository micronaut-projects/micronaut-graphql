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
package io.micronaut.graphql.client.interceptor

import io.micronaut.graphql.client.GraphQLClientObserver
import io.micronaut.graphql.client.GraphQLResponseError
import io.micronaut.json.tree.JsonNode
import reactor.core.Disposable
import reactor.core.publisher.BaseSubscriber
import reactor.core.publisher.Flux
import reactor.core.publisher.Sinks
import spock.lang.Specification
import spock.lang.Unroll

import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.function.Function
import java.util.function.Supplier

class CallObserversSpec extends Specification {

    List<GraphQLClientObserver.Outcome> ends = new CopyOnWriteArrayList<>()

    GraphQLClientObserver observer = { call ->
        { outcome, failure -> ends.add(outcome) } as GraphQLClientObserver.Observation
    }

    CallObservers observers = new CallObservers([observer], { errors -> [] } as Function)

    Supplier<GraphQLClientObserver.Call> call = { new CallObservers.ClientCall("id", null, "subscription") }

    void "without an observer the values are those that are built from the responses"() {
        given:
        Flux<JsonNode> responses = Flux.never()
        Flux<String> built = Flux.never()

        expect:
        new CallObservers([], { errors -> [] } as Function)
            .values(call, false, responses, { r -> r.is(responses) ? built : null } as Function)
            .is(built)
    }

    void "the demand of the subscriber reaches the responses as it is"() {
        given:
        List<Long> requests = []
        Flux<JsonNode> responses = Flux.range(1, 5).map { JsonNode.createNumberNode(it) }.doOnRequest { requests.add(it) }
        def subscriber = new BaseSubscriber<JsonNode>() {
            @Override
            protected void hookOnSubscribe(org.reactivestreams.Subscription subscription) {
                subscription.request(1)
            }
        }

        when:
        observers.values(call, false, responses, Function.identity()).subscribe(subscriber)

        then:
        requests == [1L]

        cleanup:
        subscriber.cancel()
    }

    @Unroll
    void "of responses that are cumulative #cumulative the observer is given #given"() {
        given:
        List<List<String>> seen = []
        GraphQLClientObserver errorObserver = { c ->
            new GraphQLClientObserver.Observation() {
                @Override
                void errors(List<GraphQLResponseError> errors) {
                    seen.add(errors*.message())
                }

                @Override
                void end(GraphQLClientObserver.Outcome outcome, Throwable failure) {
                }
            }
        }
        def read = { JsonNode errors -> errors.values().collect { new GraphQLResponseError(it.stringValue, [], null, [:]) } }
        def response = { List<String> messages ->
            JsonNode.createObjectNode([errors: JsonNode.createArrayNode(messages.collect { JsonNode.createStringNode(it) })])
        }

        when:
        new CallObservers([errorObserver], read as Function)
            .values(call, cumulative, Flux.just(response(["a"]), response(["a"]), response(["a", "b"])), Function.identity())
            .blockLast()

        then:
        seen == given

        where:
        cumulative | given
        true       | [["a"], ["b"]]
        false      | [["a"], ["a"], ["a", "b"]]
    }

    @Unroll
    void "an observer that throws an error harms neither a #caller nor the next observer"() {
        given:
        GraphQLClientObserver overflowing = { c ->
            new GraphQLClientObserver.Observation() {
                @Override
                void errors(List<GraphQLResponseError> errors) {
                    throw new StackOverflowError("errors")
                }

                @Override
                void end(GraphQLClientObserver.Outcome outcome, Throwable failure) {
                    throw new StackOverflowError("end")
                }
            }
        }
        def both = new CallObservers([overflowing, observer],
            { errors -> [new GraphQLResponseError("m", [], null, [:])] } as Function)
        Flux<JsonNode> responses = Flux.just(JsonNode.createObjectNode([:]))

        when:
        def result = receive(both, call, responses)

        then:
        result == JsonNode.createObjectNode([:])
        ends == [GraphQLClientObserver.Outcome.COMPLETED]

        where:
        caller            | receive
        "blocking caller" | { o, c, r -> o.value(c, false, r, { f -> f.next() } as Function).block(Duration.ofSeconds(5)) }
        "future"          | { o, c, r -> o.value(c, false, r, { f -> f.next() } as Function).toFuture().get(5, TimeUnit.SECONDS) }
        "subscription"    | { o, c, r -> o.values(c, false, r, Function.identity()).blockLast(Duration.ofSeconds(5)) }
    }

    @Unroll
    void "an observer that cancels as it is told of the end of a #shape is told of one end"() {
        given:
        Disposable subscription = null
        GraphQLClientObserver cancelling = { c ->
            { outcome, failure ->
                ends.add(outcome)
                subscription.dispose()
            } as GraphQLClientObserver.Observation
        }
        def cancelled = new CallObservers([cancelling], { errors -> [] } as Function)
        Sinks.Many<JsonNode> sink = Sinks.many().unicast().onBackpressureBuffer()
        subscription = subscribe(cancelled, call, sink.asFlux())

        when:
        sink.tryEmitNext(JsonNode.createNumberNode(1))
        sink.tryEmitComplete()

        then:
        ends == [GraphQLClientObserver.Outcome.COMPLETED]

        where:
        shape          | subscribe
        "single value" | { o, c, r -> o.value(c, false, r, { f -> f.next() } as Function).subscribe() }
        "stream"       | { o, c, r -> o.values(c, false, r, Function.identity()).subscribe() }
    }

    void "a call whose value arrives as it is cancelled ends once"() {
        given:
        def executor = Executors.newFixedThreadPool(2)

        when:
        500.times {
            Sinks.One<JsonNode> sink = Sinks.one()
            def subscription = observers.value(call, false, sink.asMono().flux(), { r -> r.next() } as Function).subscribe()
            def barrier = new CyclicBarrier(2)
            def emitted = executor.submit({ barrier.await(); sink.tryEmitValue(JsonNode.createNumberNode(1)) } as Runnable)
            def cancelled = executor.submit({ barrier.await(); subscription.dispose() } as Runnable)
            emitted.get(10, TimeUnit.SECONDS)
            cancelled.get(10, TimeUnit.SECONDS)
        }

        then:
        ends.size() == 500

        cleanup:
        executor.shutdownNow()
    }
}
