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

import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.CoreSubscriber;
import reactor.core.publisher.Operators;
import reactor.util.context.Context;

import java.util.concurrent.CompletionException;

/**
 * The events of a subscription, whose source is the application's own. The subscriber is told of
 * what subscribing to the source throws, and what cancelling it throws is logged, so that whoever
 * cancels the events goes on to tell the subscriber that they ended, and to release what the
 * operation used.
 *
 * @param source the source of the events
 * @param <T>    the type of the events
 * @since 6.0.0
 */
record EventSource<T>(Publisher<? extends T> source) implements Publisher<T> {

    private static final Logger LOG = LoggerFactory.getLogger(EventSource.class);

    @Override
    public void subscribe(Subscriber<? super T> subscriber) {
        EventSubscriber<T> events = new EventSubscriber<>(Operators.toCoreSubscriber(subscriber));
        try {
            source.subscribe(events);
        } catch (RuntimeException | Error e) {
            events.subscribeFailed(e);
        }
    }

    /**
     * Passes on the signals of the source, and the requests of the subscriber.
     *
     * @param <T> the type of the events
     */
    private static final class EventSubscriber<T> implements CoreSubscriber<T>, Subscription {
        private final CoreSubscriber<? super T> actual;
        private @Nullable Subscription subscription;
        // cancelled, or told that the events ended
        private volatile boolean ended;

        EventSubscriber(CoreSubscriber<? super T> actual) {
            this.actual = actual;
        }

        void subscribeFailed(Throwable e) {
            if (ended) {
                LOG.warn("The source of the events of a subscription failed once they ended", e);
                return;
            }
            if (subscription == null) {
                onSubscribe(Operators.emptySubscription());
            }
            // as an exception: Reactor throws some errors, such as a LinkageError, rather than signals them
            onError(e instanceof Error ? new CompletionException(e) : e);
        }

        @Override
        public Context currentContext() {
            return actual.currentContext();
        }

        @Override
        public void onSubscribe(Subscription subscription) {
            this.subscription = subscription;
            actual.onSubscribe(this);
        }

        @Override
        public void onNext(T event) {
            actual.onNext(event);
        }

        @Override
        public void onError(Throwable error) {
            ended = true;
            actual.onError(error);
        }

        @Override
        public void onComplete() {
            ended = true;
            actual.onComplete();
        }

        @Override
        public void request(long n) {
            if (subscription != null) {
                subscription.request(n);
            }
        }

        @Override
        public void cancel() {
            ended = true;
            try {
                if (subscription != null) {
                    subscription.cancel();
                }
            } catch (RuntimeException | Error e) {
                LOG.warn("The source of the events of a subscription could not be cancelled", e);
            }
        }
    }
}
