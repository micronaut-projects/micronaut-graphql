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
package io.micronaut.graphql;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.async.propagation.ReactorPropagation;
import io.micronaut.core.propagation.PropagatedContext;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscription;
import reactor.core.CoreSubscriber;
import reactor.core.publisher.Flux;
import reactor.util.context.Context;

import java.util.Objects;

/**
 * A stream whose source runs in the context of a request. The thread that delivers a stream, such
 * as the event loop of a connection, subscribes to its source, requests its elements, which a
 * source like {@code Flux.fromIterable} gives within that call, and cancels it. That thread runs in
 * no context, or in that of something else.
 *
 * <p>The elements are passed on by whatever thread gives them: an operator that needs the context
 * of the request uses {@link StreamErrors#signalled(PropagatedContext, java.util.function.Supplier)}.</p>
 *
 * @param <T> the type of the elements
 * @since 6.0.0
 */
@Internal
public final class ContextFlux<T> extends Flux<T> {

    private final PropagatedContext context;
    private final Publisher<T> source;

    private ContextFlux(PropagatedContext context, Publisher<T> source) {
        this.context = context;
        this.source = Objects.requireNonNull(source, "source");
    }

    /**
     * @param source the source
     * @param <T>    the type of its elements
     * @return the stream of the source, which runs in the context that is current now, if there is one
     */
    public static <T> Flux<T> inCurrent(Publisher<T> source) {
        PropagatedContext context = PropagatedContext.getOrEmpty();
        return context.getAllElements().isEmpty() ? Flux.from(source) : new ContextFlux<>(context, source);
    }

    @Override
    public void subscribe(CoreSubscriber<? super T> subscriber) {
        context.propagate(() -> source.subscribe(new ContextSubscriber<>(context, subscriber)));
    }

    private static final class ContextSubscriber<T> implements CoreSubscriber<T>, Subscription {

        private final PropagatedContext context;
        private final CoreSubscriber<? super T> subscriber;
        private final Context reactorContext;
        private Subscription subscription;

        ContextSubscriber(PropagatedContext context, CoreSubscriber<? super T> subscriber) {
            this.context = context;
            this.subscriber = subscriber;
            // the operators of the source restore the context of the thread from there, with the
            // hooks of Micronaut Reactor
            this.reactorContext = ReactorPropagation.addPropagatedContext(subscriber.currentContext(), context);
        }

        @Override
        public Context currentContext() {
            return reactorContext;
        }

        @Override
        public void onSubscribe(Subscription s) {
            subscription = s;
            subscriber.onSubscribe(this);
        }

        @Override
        public void onNext(T element) {
            subscriber.onNext(element);
        }

        @Override
        public void onError(Throwable error) {
            subscriber.onError(error);
        }

        @Override
        public void onComplete() {
            subscriber.onComplete();
        }

        @Override
        public void request(long n) {
            context.propagate(() -> subscription.request(n));
        }

        @Override
        public void cancel() {
            context.propagate(subscription::cancel);
        }
    }
}
