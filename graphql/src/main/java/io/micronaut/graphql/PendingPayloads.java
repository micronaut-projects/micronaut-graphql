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

import graphql.ExecutionResult;
import graphql.incremental.DelayedIncrementalPartialResult;
import graphql.incremental.IncrementalExecutionResult;
import graphql.incremental.IncrementalExecutionResultImpl;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The incremental payloads of the executions of a request, until the request completes: those
 * its result does not deliver are discarded then.
 *
 * @since 6.0.0
 */
@Internal
final class PendingPayloads {

    // guarded by this: what discards the payloads of each execution, and whether they were subscribed
    private final Map<Publisher<?>, Runnable> discards = new HashMap<>();
    // guarded by this
    private final Map<Publisher<?>, AtomicBoolean> subscriptions = new HashMap<>();
    // guarded by this: whether the request has completed, after which nothing it gives can
    // deliver payloads that are added
    private boolean finished;

    /**
     * Adds the payloads of an execution, or discards them at once if the request has completed
     * already: an interceptor that raced the execution against a fallback completed it with
     * another result.
     */
    void add(Publisher<?> payloads, AtomicBoolean subscribed, Runnable discard) {
        synchronized (this) {
            if (!finished) {
                discards.put(payloads, discard);
                subscriptions.put(payloads, subscribed);
                return;
            }
        }
        discard.run();
    }

    /**
     * Gives the result of the request to its caller. The payloads it does not deliver are
     * discarded; if an interceptor gave payloads of its own, which may or may not subscribe to
     * those of the executions, the ones they never subscribed to are discarded once they end.
     *
     * @param result the result of the request
     * @return the result the caller gets
     */
    ExecutionResult deliver(ExecutionResult result) {
        Publisher<?> delivered = publisher(result);
        boolean own;
        synchronized (this) {
            own = delivered != null && !discards.containsKey(delivered) && !discards.isEmpty();
            if (own) {
                finished = true;
            }
        }
        if (own) {
            if (result instanceof IncrementalExecutionResult incremental) {
                Publisher<DelayedIncrementalPartialResult> items = incremental.getIncrementalItemPublisher();
                return IncrementalExecutionResultImpl.fromIncrementalExecutionResult(incremental)
                        .incrementalItemPublisher(Flux.from(items).doFinally(signal -> discardUnsubscribed()))
                        .build();
            }
            Flux<?> events = Flux.from(delivered).doFinally(signal -> discardUnsubscribed());
            return result.transform(builder -> builder.data(events));
        }
        discardUnlessDelivered(result);
        return result;
    }

    /**
     * @return the incremental payloads or the subscription events that a result delivers, or
     * {@code null}
     */
    private static @Nullable Publisher<?> publisher(@Nullable ExecutionResult result) {
        if (result instanceof IncrementalExecutionResult incremental) {
            return incremental.getIncrementalItemPublisher();
        }
        return result != null && result.isDataPresent() && result.getData() instanceof Publisher<?> events ? events : null;
    }

    private void discardUnsubscribed() {
        List<Runnable> dropped = new ArrayList<>();
        synchronized (this) {
            discards.forEach((payloads, discard) -> {
                AtomicBoolean subscribed = subscriptions.get(payloads);
                if (subscribed == null || !subscribed.get()) {
                    dropped.add(discard);
                }
            });
            discards.clear();
            subscriptions.clear();
        }
        for (Runnable discard : dropped) {
            discard.run();
        }
    }

    /**
     * @param result the result of the request, or {@code null} when it failed
     */
    void discardUnlessDelivered(@Nullable ExecutionResult result) {
        List<Runnable> dropped;
        synchronized (this) {
            finished = true;
            Publisher<?> delivered = publisher(result);
            // a result without a payload or event publisher delivers none of them
            if (delivered != null) {
                discards.remove(delivered);
            }
            dropped = new ArrayList<>();
            discards.forEach((payloads, discard) -> {
                // payloads that an interceptor subscribed to, as one that took the first event,
                // are its own to end: subscribing again would run the source a second time
                AtomicBoolean subscribed = subscriptions.get(payloads);
                if (subscribed == null || !subscribed.get()) {
                    dropped.add(discard);
                }
            });
            discards.clear();
            subscriptions.clear();
        }
        for (Runnable discard : dropped) {
            discard.run();
        }
    }
}
