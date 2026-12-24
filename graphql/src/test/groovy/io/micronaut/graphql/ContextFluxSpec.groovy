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
package io.micronaut.graphql

import io.micronaut.core.async.propagation.ReactorPropagation
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.graphql.persisted.PersistedDocumentInterceptorSpec.FailingContextElement
import io.micronaut.graphql.persisted.PersistedDocumentInterceptorSpec.TestContextElement
import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import reactor.core.Disposable
import reactor.core.publisher.BaseSubscriber
import reactor.core.publisher.Flux
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Supplier

class ContextFluxSpec extends Specification {

    void "a source is subscribed to, asked for elements and cancelled in the context that the stream was made in"() {
        given:
        List<String> seen = []
        Publisher<String> source = { Subscriber<? super String> subscriber ->
            seen << "subscribed in " + current()
            subscriber.onSubscribe(new Subscription() {
                @Override
                void request(long n) {
                    seen << "asked for " + n + " in " + current()
                    subscriber.onNext("element")
                }

                @Override
                void cancel() {
                    seen << "cancelled in " + current()
                }
            })
        } as Publisher<String>
        Flux<String> stream = inContext(new TestContextElement("request")) { ContextFlux.inCurrent(source) }
        List<String> received = []

        when: "a thread without a context reads the stream"
        onAnotherThread {
            stream.subscribe(new BaseSubscriber<String>() {
                @Override
                protected void hookOnSubscribe(Subscription subscription) {
                    subscription.request(2)
                }

                @Override
                protected void hookOnNext(String element) {
                    received << element
                    cancel()
                }
            })
        }

        then:
        received == ["element"]
        seen == ["subscribed in request", "asked for 2 in request", "cancelled in request"]
    }

    void "a source sees the Reactor context of the subscriber, with the context that the stream was made in"() {
        given:
        Flux<String> source = Flux.deferContextual {
            Flux.just(it.get("key") as String, ReactorPropagation.findContextElement(it, TestContextElement).get().value)
        }

        expect:
        inContext(new TestContextElement("request")) { ContextFlux.inCurrent(source) }
                .contextWrite { it.put("key", "value") }.collectList().block() == ["value", "request"]
    }

    void "a stream fails when its context cannot be restored"() {
        given:
        Flux<String> stream = inContext(new FailingContextElement(Thread.currentThread())) { ContextFlux.inCurrent(Flux.just("element")) }

        when:
        Throwable error = onAnotherThread { stream.materialize().blockLast().throwable }

        then:
        error.message == "no context"
    }

    void "a source of a stream that is made in no context runs in that of the subscriber"() {
        given:
        Flux<String> stream = ContextFlux.inCurrent(Flux.defer { Flux.just(current()) })

        expect:
        inContext(new TestContextElement("subscriber")) { stream.collectList().block() } == ["subscriber"]
    }

    void "a stream made in #where fails when its source throws a #failure.class.simpleName #moment"() {
        given:
        Flux<String> stream = make { ContextFlux.inCurrent(source(failure)) }

        when:
        Throwable error = stream.materialize().collectList().toFuture().get(3, TimeUnit.SECONDS).last().throwable

        then:
        GraphQLErrorMapper.unwrap(error).is(failure)

        where:
        [[where, make], [moment, source], failure] << [
                [["a context", { action -> inContext(new TestContextElement("request"), action) }],
                 ["no context", { action -> action.call() }]],
                [["as it is subscribed to", { Throwable e -> { subscriber -> throw e } as Publisher<String> }],
                 ["once it is subscribed to", { Throwable e -> Flux.create { throw e } }],
                 ["as it is asked for elements", { Throwable e -> Flux.generate { throw e } }]],
                [new IllegalStateException("failed"), new NoClassDefFoundError("example/Missing")]
        ].combinations()
    }

    void "a source that throws as it is asked for elements is cancelled"() {
        given:
        AtomicInteger cancelled = new AtomicInteger()
        Publisher<String> source = { Subscriber<? super String> subscriber ->
            subscriber.onSubscribe(new Subscription() {
                @Override
                void request(long n) {
                    throw new NoClassDefFoundError("example/Missing")
                }

                @Override
                void cancel() {
                    cancelled.incrementAndGet()
                }
            })
        } as Publisher<String>

        when:
        ContextFlux.inCurrent(source).materialize().collectList().toFuture().get(3, TimeUnit.SECONDS)

        then:
        cancelled.get() == 1
    }

    void "a source is cancelled once, though the thread that cancels it cannot restore the context of the stream"() {
        given:
        AtomicInteger cancelled = new AtomicInteger()
        Flux<String> stream = inContext(new FailingContextElement(Thread.currentThread())) {
            ContextFlux.inCurrent(Flux.<String> never().doOnCancel { cancelled.incrementAndGet() })
        }
        Disposable subscription = stream.subscribe()

        when:
        onAnotherThread { subscription.dispose() }

        then:
        cancelled.get() == 1
    }

    void "cancelling a stream whose source throws a #failure.class.simpleName as it is cancelled returns"() {
        given:
        Flux<String> stream = ContextFlux.inCurrent(Flux.create { sink -> sink.onCancel { throw failure } })

        when:
        stream.subscribe().dispose()

        then:
        noExceptionThrown()

        where:
        failure << [new IllegalStateException("cannot be cancelled"), new NoClassDefFoundError("example/Missing")]
    }

    private static String current() {
        return PropagatedContext.getOrEmpty().find(TestContextElement).map { it.value }.orElse("none")
    }

    private static <T> T inContext(def element, Supplier<T> action) {
        return PropagatedContext.empty().plus(element).propagate(action)
    }

    private static <T> T onAnotherThread(Supplier<T> action) {
        CompletableFuture<T> result = new CompletableFuture<>()
        Thread.start {
            try {
                result.complete(action.get())
            } catch (Throwable e) {
                result.completeExceptionally(e)
            }
        }
        return result.get(5, TimeUnit.SECONDS)
    }
}
