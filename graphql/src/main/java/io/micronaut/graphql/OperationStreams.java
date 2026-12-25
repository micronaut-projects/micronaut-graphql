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

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphqlErrorBuilder;
import graphql.incremental.DeferPayload;
import graphql.incremental.DelayedIncrementalPartialResult;
import graphql.incremental.DelayedIncrementalPartialResultImpl;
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
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;
import reactor.core.publisher.Sinks;
import reactor.core.publisher.SynchronousSink;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * What an operation gives after its result: the events of a subscription, or the incremental
 * payloads of an operation that defers fragments, until they end, are cancelled, time out, or the
 * executor closes.
 *
 * @since 6.0.0
 */
@Internal
final class OperationStreams {

    static final String NOT_ENDED = "An operation could not be ended as the executor closed";

    private static final Logger LOG = LoggerFactory.getLogger(OperationStreams.class);

    private final Map<ExecutionInput, Runnable> inFlight;
    private final GraphQLErrorMapper errorMapper;
    private final Supplier<@Nullable TimeoutSweeper> timeoutSweeper;
    private volatile boolean closed;

    /**
     * @param inFlight       what ends each execution that is delivering events or payloads, when the
     *                       executor closes
     * @param errorMapper    maps the errors of the payloads
     * @param timeoutSweeper gives the sweeper that times out the requests, or {@code null} once the
     *                       executor is closed
     */
    OperationStreams(Map<ExecutionInput, Runnable> inFlight, GraphQLErrorMapper errorMapper,
                     Supplier<@Nullable TimeoutSweeper> timeoutSweeper) {
        this.inFlight = inFlight;
        this.errorMapper = errorMapper;
        this.timeoutSweeper = timeoutSweeper;
    }

    /**
     * Ends the events and the payloads that are still being delivered, each on a thread of its own,
     * as its subscriber may block, and those that are added from now on.
     *
     * @return completes once they are ended
     */
    CompletableFuture<Void> close() {
        closed = true;
        // one that is added meanwhile sees that the executor is closed
        List<CompletableFuture<Void>> ending = new ArrayList<>();
        for (ExecutionInput executionInput : inFlight.keySet()) {
            ending.add(CompletableFuture.runAsync(() -> endOnClose(executionInput), TimeoutSweeper.defaultShutdownCompleter()));
        }
        return CompletableFuture.allOf(ending.toArray(CompletableFuture[]::new));
    }

    /**
     * The incremental payloads of an execution, within what is left of the request's deadline,
     * with their errors mapped. They cancel the execution when they are cancelled, and release
     * its registry once they end.
     */
    ExecutionResult payloads(IncrementalExecutionResult incremental, ExecutionInput executionInput,
                             @Nullable FetchEnvironments environments, Runnable release,
                             @Nullable PendingPayloads pending, @Nullable OwnThreads threads,
                             AtomicReference<@Nullable Runnable> discardOut) {
        // the deferred fragments are fetched, and their errors mapped, in the context of the request,
        // whichever thread subscribes to the payloads, asks for more, cancels them or gives them
        PropagatedContext context = PropagatedContext.getOrEmpty();
        Flux<DelayedIncrementalPartialResult> source = ContextFlux.inCurrent(incremental.getIncrementalItemPublisher());
        DeferredFragments fragments = executionInput.getGraphQLContext().get(DeferredFragments.KEY);
        // the deadline of payloads that no one has subscribed to yet, which the sweeper keeps
        AtomicReference<TimeoutSweeper.@Nullable Entry> unsubscribed = new AtomicReference<>();
        Runnable end = once(() -> {
            inFlight.remove(executionInput);
            TimeoutSweeper.Entry entry = unsubscribed.get();
            if (entry != null) {
                entry.complete();
                entry.done();
            }
            release.run();
        });
        AtomicBoolean subscribed = new AtomicBoolean();
        AtomicBoolean cancelled = new AtomicBoolean();
        StopSignal<DelayedIncrementalPartialResult> stop = new StopSignal<>();
        Observations observing = executionInput.getGraphQLContext().get(Observations.class);
        // the payloads as the caller gets them, unless an interceptor gives others
        AtomicReference<@Nullable Publisher<?>> given = new AtomicReference<>();
        Runnable endOnShutdown = once(() -> {
            end.run();
            if (observing != null) {
                // the last payload may have been given to a subscriber that is not done with it
                DelayedIncrementalPartialResult last = stop.lastDelivered();
                observing.end(given.get(), last != null ? last : errorMapper.mapErrors(shutDown(fragments), environments));
            }
        });
        UnaryOperator<DelayedIncrementalPartialResult> mapErrors =
                payload -> StreamErrors.signalled(context, () -> errorMapper.mapErrors(payload, environments));
        // the errors are mapped within the deadline, which ends the payloads while a resolver is
        // still at work. A payload that cancelling a pending fetch completes, as the payloads are
        // cancelled, is not delivered
        Flux<DelayedIncrementalPartialResult> mapped = source.filter(payload -> !cancelled.get()).map(mapErrors);
        Flux<DelayedIncrementalPartialResult> payloads = stop.end(
                        threads == null ? mapped : withinDeadline(mapped, executionInput, fragments, threads, unsubscribed, mapErrors, observing),
                        payload -> !payload.hasNext(),
                        subscribed,
                        () -> {
                            InFlightFetches.cancel(executionInput);
                            endOnShutdown.run();
                        },
                        () -> {
                            if (observing != null) {
                                observing.stopped(GraphQLRequestOutcome.CANCELLED);
                            }
                            return mapErrors.apply(shutDown(fragments));
                        })
                // no payload follows one whose errors could not be mapped
                .doOnError(error -> InFlightFetches.cancel(executionInput))
                .doOnSubscribe(subscription -> subscribed.set(true))
                .doOnCancel(() -> {
                    cancelled.set(true);
                    InFlightFetches.cancel(executionInput);
                })
                .doFinally(signal -> end.run());
        given.set(payloads);
        // payloads that no one subscribes to, because an interceptor replaced the result, are
        // discarded once the request completes
        Flux<DelayedIncrementalPartialResult> discarded = payloads;
        Runnable discard = once(() -> {
            // the hooks of the payloads run only for a subscriber: one subscribes and cancels,
            // which cancels the execution. It subscribes first, as GraphQL Java gives the payloads
            // of a cancelled execution to no subscriber
            ExecutionResults.cancelUnsubscribed(discarded);
            stop.discarded();
            InFlightFetches.cancel(executionInput);
            end.run();
        });
        discardOut.set(discard);
        Runnable shutDown = shutDown(stop, subscribed, discard, executionInput, endOnShutdown);
        endOnClose(executionInput, shutDown);
        if (threads != null) {
            endUnsubscribed(source, executionInput, threads, unsubscribed, () -> {
                end.run();
                if (observing != null) {
                    observing.endUnsubscribed(given.get(), errorMapper.mapErrors(timedOut(fragments, threads), environments));
                }
            }, shutDown);
        }
        if (pending != null) {
            pending.add(payloads, subscribed, discard);
        }
        return IncrementalExecutionResultImpl.fromIncrementalExecutionResult(incremental)
                .incrementalItemPublisher(payloads)
                .build();
    }

    /**
     * The events of a subscription, which cancel the execution when they are cancelled, and
     * release its registry once they end.
     */
    Flux<Object> events(Publisher<?> source, ExecutionInput executionInput, Runnable release,
                        @Nullable PendingPayloads pending, AtomicReference<@Nullable Runnable> discardOut) {
        AtomicBoolean subscribed = new AtomicBoolean();
        StopSignal<Object> stop = new StopSignal<>();
        // cancelling a pending fetch completes it, and GraphQL Java may then give an event as the
        // subscription is cancelled, which is not delivered
        Flux<Object> events = stop.end(Flux.<Object>from(source)
                                .doOnSubscribe(subscription -> subscribed.set(true))
                                .doOnCancel(() -> InFlightFetches.cancel(executionInput))
                                .filter(event -> !InFlightFetches.isCancelled(executionInput)),
                        event -> false,
                        subscribed,
                        () -> {
                            InFlightFetches.cancel(executionInput);
                            release.run();
                        },
                        () -> errorMapper.notExecutedResult(GraphQLErrorType.UNAVAILABLE, TimeoutSweeper.SHUTDOWN_MESSAGE))
                .doFinally(signal -> {
                    inFlight.remove(executionInput);
                    release.run();
                });
        Runnable discard = once(() -> {
            ExecutionResults.cancelUnsubscribed(events);
            stop.discarded();
        });
        discardOut.set(discard);
        endOnClose(executionInput, shutDown(stop, subscribed, discard, executionInput, release));
        if (pending != null) {
            // events that no one subscribes to, because an interceptor replaced the result, are
            // subscribed to and cancelled once the request completes, which cancels the execution
            // and releases its registry
            pending.add(events, subscribed, discard);
        }
        return events;
    }

    /**
     * Keeps the request's deadline for payloads that no one has subscribed to: the initial result
     * ended the request for the sweeper, and the timer of the payloads runs only for a subscriber.
     * Once it passes, the execution is cancelled, its registry released and the observations of
     * the request completed, and a caller that subscribes later gets the timeout.
     */
    private void endUnsubscribed(Publisher<?> source, ExecutionInput executionInput, OwnThreads threads,
                                 AtomicReference<TimeoutSweeper.@Nullable Entry> unsubscribed, Runnable end, Runnable shutDown) {
        TimeoutSweeper sweeper = timeoutSweeper.get();
        if (sweeper == null) {
            // closed, which ends the payloads
            return;
        }
        CompletableFuture<ExecutionResult> expired = new CompletableFuture<>();
        TimeoutSweeper.Entry entry = sweeper.register(expired, null, threads.timeout(), threads.deadlineNanos(), null);
        unsubscribed.set(entry);
        // only the sweeper completes it
        expired.whenComplete((result, error) -> {
            if (!entry.isTimedOut()) {
                shutDown.run();
                return;
            }
            try {
                // what instruments the operation ends with its payloads
                ExecutionResults.cancelUnsubscribed(source);
                threads.stop();
                InFlightFetches.cancel(executionInput);
                threads.interrupt();
            } finally {
                end.run();
            }
        });
    }

    /**
     * Has closing the executor run what ends the events or the payloads of an execution, or runs
     * it now if the executor is closed already.
     */
    private void endOnClose(ExecutionInput executionInput, Runnable shutDown) {
        inFlight.put(executionInput, shutDown);
        if (closed) {
            endOnClose(executionInput);
        }
    }

    private void endOnClose(ExecutionInput executionInput) {
        Runnable shutDown = inFlight.remove(executionInput);
        if (shutDown == null) {
            return;
        }
        try {
            shutDown.run();
        } catch (RuntimeException e) {
            // the others are still ended
            LOG.warn(NOT_ENDED, e);
        }
    }

    /**
     * @return what ends the events or the payloads of an execution when the executor closes, once:
     * it cancels their source, tells whoever subscribed to them, cancels the execution and
     * releases its registry, whether or not anyone subscribed or asks for more
     */
    private static Runnable shutDown(StopSignal<?> stop, AtomicBoolean subscribed, Runnable discard, ExecutionInput executionInput,
                                     Runnable release) {
        return once(() -> {
            try {
                stop.stop();
                if (!subscribed.get()) {
                    discard.run();
                }
                InFlightFetches.cancel(executionInput);
            } finally {
                release.run();
            }
        });
    }

    /**
     * The payloads, ended with a timeout error once the request's deadline passes: the deadline
     * is one for the whole request, and each payload waits only for what is left of it.
     *
     * @param mapErrors maps the errors of the last payload, that of the timeout, as those of the
     *                  source are
     */
    private static Flux<DelayedIncrementalPartialResult> withinDeadline(Flux<DelayedIncrementalPartialResult> payloadSource,
                                                                         ExecutionInput executionInput,
                                                                         @Nullable DeferredFragments fragments,
                                                                         OwnThreads threads,
                                                                         AtomicReference<TimeoutSweeper.@Nullable Entry> unsubscribed,
                                                                         UnaryOperator<DelayedIncrementalPartialResult> mapErrors,
                                                                         @Nullable Observations observing) {
        long deadlineNanos = threads.deadlineNanos();
        // what is left is measured when the payloads are subscribed, which a caller may do well
        // after it got the initial result, and again after each payload
        Flux<DelayedIncrementalPartialResult> payloads = Flux.defer(() -> {
            TimeoutSweeper.Entry entry = unsubscribed.get();
            if (entry != null) {
                // from here on the timer below keeps the deadline, unless the sweeper was first
                entry.complete();
                if (entry.isTimedOut()) {
                    return Flux.error(new TimeoutException());
                }
                entry.done();
            }
            if (System.nanoTime() - deadlineNanos >= 0) {
                // the deadline passed before the subscription: the timeout ends the payloads at
                // once, though one is ready. The source is subscribed and cancelled, so that its
                // hooks still run
                ExecutionResults.cancelUnsubscribed(payloadSource);
                return Flux.error(new TimeoutException());
            }
            // the last payload starts no timer: the source completes right after it, and a timeout, such as
            // of a subscriber that took longer than what was left for it, would be a second last payload
            return payloadSource.timeout(Mono.delay(untilDeadline(deadlineNanos)),
                            payload -> payload.hasNext() ? Mono.delay(untilDeadline(deadlineNanos)) : Mono.never())
                    .handle((payload, sink) -> deliverInTime(payload, sink, deadlineNanos, fragments));
        });
        return payloads.onErrorResume(TimeoutException.class, t -> {
            // the deferred fragments in progress are stopped, as the rest of the request would be
            threads.stop();
            InFlightFetches.cancel(executionInput);
            threads.interrupt();
            if (observing != null) {
                observing.stopped(GraphQLRequestOutcome.TIMEOUT);
            }
            return Mono.just(mapErrors.apply(timedOut(fragments, threads)));
        });
    }

    /**
     * Delivers a payload, unless it arrives once the deadline has passed, before the timer fires: its
     * fragments are then reported as timed out.
     */
    private static void deliverInTime(DelayedIncrementalPartialResult payload, SynchronousSink<DelayedIncrementalPartialResult> sink,
                                      long deadlineNanos, @Nullable DeferredFragments fragments) {
        if (System.nanoTime() - deadlineNanos >= 0) {
            sink.error(new TimeoutException());
            return;
        }
        if (fragments != null) {
            fragments.delivered(payload);
        }
        sink.next(payload);
    }

    private static DelayedIncrementalPartialResult timedOut(@Nullable DeferredFragments fragments, OwnThreads threads) {
        return unfinished(fragments, "The operation did not complete within " + threads.timeout(), GraphQLErrorType.TIMEOUT);
    }

    private static DelayedIncrementalPartialResult shutDown(@Nullable DeferredFragments fragments) {
        return unfinished(fragments, TimeoutSweeper.SHUTDOWN_MESSAGE, GraphQLErrorType.UNAVAILABLE);
    }

    /**
     * @return the last result of an operation that ends before its payloads: an error for each
     * deferred fragment that was not delivered, at its path, or one without a path if none is known
     */
    private static DelayedIncrementalPartialResult unfinished(@Nullable DeferredFragments fragments, String message, GraphQLErrorType type) {
        List<DeferredFragments.Fragment> pending = fragments == null ? List.of() : fragments.pending();
        List<IncrementalPayload> payloads = new ArrayList<>(Math.max(1, pending.size()));
        if (pending.isEmpty()) {
            payloads.add(DeferPayload.newDeferredItem()
                    .errors(List.of(GraphqlErrorBuilder.newError().message(message).errorType(type).build()))
                    .build());
        }
        for (DeferredFragments.Fragment fragment : pending) {
            payloads.add(DeferPayload.newDeferredItem()
                    .path(fragment.path())
                    .label(fragment.label())
                    .errors(List.of(GraphqlErrorBuilder.newError()
                            .message(message)
                            .errorType(type)
                            .path(fragment.path())
                            .build()))
                    .build());
        }
        return DelayedIncrementalPartialResultImpl.newIncrementalExecutionResult()
                .incrementalItems(payloads)
                .hasNext(false)
                .build();
    }

    /**
     * @return an action that runs the given one the first time it runs, and does nothing after
     */
    private static Runnable once(Runnable action) {
        AtomicBoolean ran = new AtomicBoolean();
        return () -> {
            if (ran.compareAndSet(false, true)) {
                action.run();
            }
        };
    }

    private static Duration untilDeadline(long deadlineNanos) {
        return Duration.ofNanos(Math.max(0, deadlineNanos - System.nanoTime()));
    }

    /**
     * Ends the events or the payloads of an execution from outside of their subscription.
     *
     * @param <T> their type
     */
    private static final class StopSignal<T> {

        private final Sinks.Empty<Void> signal = Sinks.empty();
        private volatile boolean stopped;
        private volatile boolean discarded;
        private final AtomicReference<@Nullable T> lastDelivered = new AtomicReference<>();

        /**
         * @return the element that says that no other follows, once the subscriber was given it
         */
        @Nullable T lastDelivered() {
            return lastDelivered.get();
        }

        void stop() {
            stopped = true;
            signal.tryEmitEmpty();
        }

        /**
         * The events or payloads were subscribed to and cancelled, as no one receives them: whoever
         * subscribes later, such as to discard the result that carries them too, gets none, and
         * their source is not subscribed to again.
         */
        void discarded() {
            discarded = true;
        }

        /**
         * @param source     the events or payloads
         * @param isLast     whether an event or a payload says that no other follows it, which
         *                   none then does
         * @param subscribed whether anyone subscribed to them
         * @param onStop     runs once their source is cancelled, before the subscriber, which may
         *                   block or ask for nothing, is given the last
         * @param last       gives what tells the subscriber that they were ended
         * @return the events or payloads, until {@link #stop()} cancels their source and gives the last
         */
        Flux<T> end(Flux<T> source, Predicate<T> isLast, AtomicBoolean subscribed, Runnable onStop, Supplier<T> last) {
            return Flux.defer(() -> {
                if (stopped && subscribed.get()) {
                    // discarded as they were stopped: the source is not subscribed to again
                    return Mono.just(last.get());
                }
                if (discarded) {
                    return Flux.empty();
                }
                AtomicBoolean terminated = new AtomicBoolean();
                return source.doOnTerminate(() -> terminated.set(true))
                        .doFinally(signalType -> {
                            if (stopped && signalType == SignalType.CANCEL) {
                                onStop.run();
                            }
                        })
                        .takeUntilOther(signal.asMono())
                        .doOnNext(element -> deliver(element, isLast))
                        .concatWith(Mono.defer(() -> terminated.get() || lastDelivered.get() != null ? Mono.empty() : Mono.just(last.get())));
            });
        }

        private void deliver(T element, Predicate<T> isLast) {
            if (isLast.test(element)) {
                lastDelivered.set(element);
            }
        }
    }
}
