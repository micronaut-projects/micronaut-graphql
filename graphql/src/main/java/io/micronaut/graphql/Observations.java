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
import graphql.GraphQLError;
import graphql.incremental.DelayedIncrementalPartialResult;
import graphql.incremental.IncrementalExecutionResult;
import graphql.incremental.IncrementalExecutionResultImpl;
import graphql.incremental.IncrementalPayload;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.propagation.PropagatedContext;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The observations of one request, which complete once.
 *
 * @since 6.0.0
 */
@Internal
final class Observations {

    private static final Logger LOG = LoggerFactory.getLogger(Observations.class);

    private final List<GraphQLRequestObserver.Observation> observations;
    // the context of the request, which its observers are told of its end in
    private final PropagatedContext context;
    private final AtomicBoolean completed = new AtomicBoolean();
    private final List<GraphQLError> payloadErrors = Collections.synchronizedList(new ArrayList<>());
    // guarded by payloadErrors: the final payload, once its errors were added
    private @Nullable DelayedIncrementalPartialResult added;
    /**
     * Whether the caller subscribed to the payloads, which then complete the observations.
     */
    private volatile boolean subscribed;
    // why the operation ended before its payloads did, whose initial result has data
    private volatile @Nullable GraphQLRequestOutcome stopped;
    // guarded by this: the initial result, once there is one
    private @Nullable IncrementalExecutionResult initial;
    // guarded by this: what ended the payloads of each execution before there was an initial result
    private final Map<Publisher<?>, DelayedIncrementalPartialResult> endedEarly = new IdentityHashMap<>(1);

    Observations(List<GraphQLRequestObserver.Observation> observations, PropagatedContext context) {
        this.observations = observations;
        this.context = context;
    }

    /**
     * Completes the observations, unless they already were.
     *
     * @param outcome how the request ended
     * @param result  the result, if the request completed with one
     * @param error   the error, if it failed or was cancelled
     */
    void complete(GraphQLRequestOutcome outcome, @Nullable ExecutionResult result, @Nullable Throwable error) {
        if (!completed.compareAndSet(false, true)) {
            return;
        }
        try {
            ContextCleanup.run(context, () -> completeEach(outcome, result, error));
        } catch (Throwable e) {
            // of the context, as the failure of an observer is caught
            LOG.warn("The context of a GraphQL request could not be left after its observers were told", e);
        }
    }

    private void completeEach(GraphQLRequestOutcome outcome, @Nullable ExecutionResult result, @Nullable Throwable error) {
        for (GraphQLRequestObserver.Observation observation : observations) {
            try {
                observation.complete(outcome, result, error);
            } catch (Throwable e) {
                LOG.warn("Observer of a GraphQL request failed", e);
            }
        }
    }

    /**
     * Records that the operation is ended before its payloads are all delivered, which is then
     * the outcome of the request.
     *
     * @param outcome why it ended
     */
    void stopped(GraphQLRequestOutcome outcome) {
        stopped = outcome;
    }

    /**
     * Completes the observations of a request whose payloads ended before the caller
     * subscribed to them.
     *
     * @param payloads the payloads of an execution of the request
     * @param last     what the caller gets if it subscribes
     */
    void endUnsubscribed(Publisher<?> payloads, DelayedIncrementalPartialResult last) {
        if (!subscribed) {
            end(payloads, last);
        }
    }

    /**
     * Completes the observations of a request whose payloads ended, whether or not the caller
     * subscribed to them or asks for the last. The payloads that an interceptor replaced with
     * its own do not end the request: those the caller got complete the observations.
     *
     * @param payloads the payloads of an execution of the request
     * @param last     the last payload
     */
    void end(Publisher<?> payloads, DelayedIncrementalPartialResult last) {
        IncrementalExecutionResult first;
        synchronized (this) {
            first = initial;
            if (first == null) {
                endedEarly.put(payloads, last);
                return;
            }
        }
        if (first.getIncrementalItemPublisher() == payloads && !completed.get()) {
            boolean timedOut = last.getIncremental() != null && last.getIncremental().stream()
                    .anyMatch(item -> item.getErrors() != null
                            && item.getErrors().stream().anyMatch(error -> error.getErrorType() == GraphQLErrorType.TIMEOUT));
            // a last payload that was not delivered was made to end the operation, and says why:
            // it timed out, or it is shutting down. A delivered one leaves the outcome alone
            if (addErrors(last)) {
                stopped(timedOut ? GraphQLRequestOutcome.TIMEOUT : GraphQLRequestOutcome.CANCELLED);
            }
            completeWith(first);
        }
    }

    // false for the final payload if its errors were added before
    private boolean addErrors(DelayedIncrementalPartialResult payload) {
        synchronized (payloadErrors) {
            if (payload == added) {
                // the last one, whose delivery and the end of the payloads both add its errors
                return false;
            }
            if (!payload.hasNext()) {
                // the others are added once, and are not kept while the next is pending
                added = payload;
            }
            if (payload.getIncremental() != null) {
                for (IncrementalPayload item : payload.getIncremental()) {
                    if (item.getErrors() != null) {
                        payloadErrors.addAll(item.getErrors());
                    }
                }
            }
            return true;
        }
    }

    private void completeWith(ExecutionResult first) {
        ExecutionResult whole;
        synchronized (payloadErrors) {
            whole = ExecutionResult.newExecutionResult().from(first).addErrors(payloadErrors).build();
        }
        GraphQLRequestOutcome ended = stopped;
        complete(ended != null ? ended : GraphQLRequestOutcome.of(whole, null), whole, null);
    }

    /**
     * @param initial the initial result of an operation that defers fragments
     * @return the result, whose payloads complete the observations once the last is
     * delivered, with the errors of the initial result and of every payload, or once they
     * are cancelled or fail
     */
    ExecutionResult untilLastPayload(IncrementalExecutionResult initial) {
        Publisher<?> delivered = initial.getIncrementalItemPublisher();
        DelayedIncrementalPartialResult ended;
        synchronized (this) {
            this.initial = initial;
            ended = endedEarly.remove(delivered);
            endedEarly.clear();
        }
        if (ended != null) {
            end(delivered, ended);
        }
        Flux<DelayedIncrementalPartialResult> payloads = Flux.from(initial.getIncrementalItemPublisher())
                .doOnSubscribe(subscription -> subscribed = true)
                .doOnNext(this::addErrors)
                .doOnComplete(() -> completeWith(initial))
                .doOnError(error -> complete(GraphQLRequestOutcome.of(null, error), initial, error))
                .doOnCancel(() -> complete(GraphQLRequestOutcome.CANCELLED, initial,
                        new CancellationException("The incremental payloads were cancelled")));
        return IncrementalExecutionResultImpl.fromIncrementalExecutionResult(initial)
                .incrementalItemPublisher(payloads)
                .build();
    }
}
