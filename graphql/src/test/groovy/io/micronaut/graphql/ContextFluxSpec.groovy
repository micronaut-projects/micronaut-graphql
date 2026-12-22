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
import reactor.core.publisher.BaseSubscriber
import reactor.core.publisher.Flux
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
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

    void "a stream that is made in no context is that of its source"() {
        given:
        Flux<String> source = Flux.just("element")

        expect:
        ContextFlux.inCurrent(source).is(source)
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
