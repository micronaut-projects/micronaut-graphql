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
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscription;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.CoreSubscriber;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Operators;
import reactor.util.context.Context;

import java.util.Objects;
import java.util.concurrent.CompletionException;

/**
 * A stream whose source is the application's own, and runs in the context of a request. The thread
 * that delivers a stream, such as the event loop of a connection, subscribes to its source, requests
 * its elements, which a source like {@code Flux.fromIterable} gives within that call, and cancels
 * it. That thread runs in no context, or in that of something else.
 *
 * <p>The subscriber is told of what the source throws as it is subscribed to or asked for elements,
 * which Reactor throws to that thread if it is an {@link Error} such as a {@link LinkageError}. What
 * cancelling the source throws is logged: an operator that cancels it goes on to tell the subscriber
 * why the stream ended, and a connection that closes goes on to cancel its other streams.</p>
 *
 * <p>The elements are passed on by whatever thread gives them: an operator that needs the context
 * of the request uses {@link StreamErrors#signalled(PropagatedContext, java.util.function.Supplier)}.</p>
 *
 * @param <T> the type of the elements
 * @since 6.0.0
 */
@Internal
public final class ContextFlux<T> extends Flux<T> {

    private static final Logger LOG = LoggerFactory.getLogger(ContextFlux.class);

    // null for a source that runs in the context of the thread, whatever it is
    private final @Nullable PropagatedContext context;
    private final Publisher<? extends T> source;

    private ContextFlux(@Nullable PropagatedContext context, Publisher<? extends T> source) {
        this.context = context;
        this.source = Objects.requireNonNull(source, "source");
    }

    /**
     * @param source the source
     * @param <T>    the type of its elements
     * @return the stream of the source, which runs in the context that is current now, if there is one
     */
    public static <T> Flux<T> inCurrent(Publisher<? extends T> source) {
        PropagatedContext context = PropagatedContext.getOrEmpty();
        return new ContextFlux<>(context.getAllElements().isEmpty() ? null : context, source);
    }

    @Override
    public void subscribe(CoreSubscriber<? super T> subscriber) {
        ContextSubscriber<T> signals = new ContextSubscriber<>(context, subscriber);
        try {
            run(context, () -> source.subscribe(signals));
        } catch (Throwable e) {
            signals.sourceFailed(e);
        }
    }

    private static void run(@Nullable PropagatedContext context, Runnable action) {
        if (context == null) {
            action.run();
        } else {
            context.propagate(action);
        }
    }

    private static final class ContextSubscriber<T> implements CoreSubscriber<T>, Subscription {

        private final @Nullable PropagatedContext context;
        private final CoreSubscriber<? super T> subscriber;
        private final Context reactorContext;
        private @Nullable Subscription subscription;
        // cancelled, or the subscriber was told that the stream ended
        private volatile boolean ended;

        ContextSubscriber(@Nullable PropagatedContext context, CoreSubscriber<? super T> subscriber) {
            this.context = context;
            this.subscriber = subscriber;
            // the operators of the source restore the context of the thread from there, with the
            // hooks of Micronaut Reactor
            this.reactorContext = context == null ? subscriber.currentContext()
                    : ReactorPropagation.addPropagatedContext(subscriber.currentContext(), context);
        }

        /**
         * Ends the stream with what the source threw, rather than signalled.
         */
        void sourceFailed(Throwable e) {
            if (ended) {
                LOG.warn("The source of a stream failed after the stream ended", e);
                return;
            }
            if (subscription == null) {
                subscriber.onSubscribe(Operators.emptySubscription());
            } else {
                cancel();
            }
            onError(e instanceof Error ? new CompletionException(e) : e);
        }

        @Override
        public Context currentContext() {
            return reactorContext;
        }

        @Override
        public void onSubscribe(Subscription s) {
            // Reactor gives a source that throws once it is subscribed to another subscription,
            // before it throws the error
            if (Operators.validate(subscription, s)) {
                subscription = s;
                subscriber.onSubscribe(this);
            }
        }

        @Override
        public void onNext(T element) {
            subscriber.onNext(element);
        }

        @Override
        public void onError(Throwable error) {
            ended = true;
            subscriber.onError(error);
        }

        @Override
        public void onComplete() {
            ended = true;
            subscriber.onComplete();
        }

        @Override
        public void request(long n) {
            Subscription source = Objects.requireNonNull(subscription, "subscription");
            try {
                run(context, () -> source.request(n));
            } catch (Throwable e) {
                sourceFailed(e);
            }
        }

        @Override
        public void cancel() {
            ended = true;
            Subscription source = Objects.requireNonNull(subscription, "subscription");
            try {
                ContextCleanup.run(context, source::cancel);
            } catch (Throwable e) {
                LOG.warn("The source of a stream could not be cancelled", e);
            }
        }
    }
}
