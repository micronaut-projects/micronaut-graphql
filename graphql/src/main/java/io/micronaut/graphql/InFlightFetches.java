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
import graphql.GraphQLContext;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.FlowAdapters;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Flow;

/**
 * The values of an execution's data fetchers that are still pending, which cancelling the
 * execution cancels: GraphQL Java's own cancellation only stops it from starting further data
 * fetchers, and leaves those that already returned a pending value to run.
 *
 * <p>A data fetcher registers the {@link CompletableFuture} it returned until the future
 * completes. Cancelling the future runs the data fetcher's own cancellation: a future that a
 * reactive {@link Publisher} was turned into cancels its subscription, and a data fetcher that
 * runs on an executor may cancel its task, with interruption.</p>
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Internal
public final class InFlightFetches {

    /**
     * The {@link graphql.GraphQLContext} key under which the pending values of an execution are held.
     */
    static final String KEY = InFlightFetches.class.getName();

    private static final Logger LOG = LoggerFactory.getLogger(InFlightFetches.class);

    // a ConcurrentHashMap allocates its table on the first insertion: an execution whose data
    // fetchers return no pending value pays for no more than the empty set
    private final Set<CompletableFuture<?>> pending = ConcurrentHashMap.newKeySet();
    private volatile boolean cancelled;

    /**
     * Registers the value that a data fetcher returned, if it is still pending, until it completes.
     * A reactive {@link Publisher} of a field that is not the root of a subscription is turned
     * into a future first, as GraphQL Java would turn it, so that cancelling the execution
     * cancels its subscription.
     *
     * @param value             the value
     * @param convertPublishers whether a {@link Publisher} is turned into a future, which it is
     *                          not in a subscription
     * @return the value, or the future the {@link Publisher} was turned into
     */
    @Nullable Object track(@Nullable Object value, boolean convertPublishers) {
        Object tracked = value;
        if (convertPublishers) {
            if (value instanceof Publisher<?> publisher) {
                tracked = Mono.from(publisher).toFuture();
            } else if (value instanceof Flow.Publisher<?> publisher) {
                tracked = Mono.from(FlowAdapters.toPublisher(publisher)).toFuture();
            }
        }
        if (tracked instanceof CompletableFuture<?> future && !future.isDone()) {
            add(future);
        }
        return tracked;
    }

    /**
     * Registers a value that an execution waits for, but that no data fetcher returned, such as
     * that of a batch loader, if it is a pending future, until it completes.
     *
     * @param context the context of the execution
     * @param value   the value
     */
    public static void register(GraphQLContext context, @Nullable Object value) {
        InFlightFetches fetches = context.get(KEY);
        if (fetches != null && value instanceof CompletableFuture<?> future && !future.isDone()) {
            fetches.add(future);
        }
    }

    /**
     * Cancels an execution: GraphQL Java starts no further data fetcher, and the pending values
     * of those that it started, which the context of the execution holds, are cancelled. What their
     * cancellation runs is the application's, and runs in the context of the operation, on whatever
     * thread ends it, such as that of the timeout.
     *
     * @param executionInput the input of the execution
     */
    static void cancel(ExecutionInput executionInput) {
        executionInput.cancel();
        InFlightFetches fetches = executionInput.getGraphQLContext().get(KEY);
        if (fetches != null) {
            ContextCleanup.run(OperationPropagatedContext.of(executionInput.getGraphQLContext()), fetches::cancel);
        }
    }

    /**
     * @return whether the execution was cancelled, after which no event of a subscription is
     * delivered
     */
    static boolean isCancelled(ExecutionInput executionInput) {
        InFlightFetches fetches = executionInput.getGraphQLContext().get(KEY);
        return fetches != null && fetches.isCancelled();
    }

    private void add(CompletableFuture<?> future) {
        pending.add(future);
        if (cancelled) {
            // the execution was cancelled while the data fetcher ran
            if (pending.remove(future)) {
                cancelQuietly(future);
            }
            return;
        }
        future.whenComplete((value, error) -> pending.remove(future));
    }

    /**
     * Cancels the values that are still pending, and those that data fetchers return from now on.
     */
    void cancel() {
        cancelled = true;
        // a value added from now on is cancelled by add
        for (CompletableFuture<?> future : List.copyOf(pending)) {
            if (pending.remove(future)) {
                cancelQuietly(future);
            }
        }
    }

    /**
     * Whoever cancels the execution goes on to cancel the other values, and to end the request,
     * though the cancellation of a value, which is its data fetcher's own, fails.
     */
    private static void cancelQuietly(CompletableFuture<?> future) {
        try {
            future.cancel(true);
        } catch (RuntimeException | Error e) {
            LOG.warn("The pending value of a data fetcher could not be cancelled", e);
        }
    }

    /**
     * @return whether the execution was cancelled
     */
    boolean isCancelled() {
        return cancelled;
    }

    /**
     * @return whether no value is pending
     */
    boolean isEmpty() {
        return pending.isEmpty();
    }
}
