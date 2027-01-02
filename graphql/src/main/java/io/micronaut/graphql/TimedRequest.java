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
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * A request that has a deadline. Either the sweeper, which times it out, or the request itself
 * claims its outcome, and completes the result with it.
 *
 * @since 6.0.0
 */
@Internal
final class TimedRequest {

    private final CompletableFuture<ExecutionResult> result = new CompletableFuture<>();
    private final OwnThreads threads;
    private final TimeoutSweeper.Entry deadline;
    /**
     * The interceptors, the customizer or the execution in progress.
     */
    @SuppressWarnings("java:S3077") // volatile publishes the reference, and what it refers to is safe to share
    private volatile @Nullable CompletionStage<ExecutionResult> chained;

    /**
     * @param sweeper times out the request
     * @param threads the threads that the request runs on
     */
    TimedRequest(TimeoutSweeper sweeper, OwnThreads threads) {
        this.threads = threads;
        // the request's threads are stopped and interrupted as soon as it times out, apart from
        // completing the result: a resolver blocked on a worker of the executor that completes
        // it, which it may hold the last of, is interrupted first, rather than waited for
        this.deadline = sweeper.register(result, null, threads.timeout(), threads.deadlineNanos(), () -> {
            threads.stop();
            threads.interrupt();
        });
        threads.deadline = deadline;
    }

    /**
     * Starts the request on a thread of its own, so that the result is returned before an
     * interceptor or a data fetcher that blocks returns.
     *
     * @param chain    the interceptors
     * @param request  the request
     * @param observed what the observers of the request put into the context of its execution
     * @return the result
     */
    CompletableFuture<ExecutionResult> start(InterceptorChain chain, GraphQLRequest request, @Nullable Map<Object, Object> observed) {
        result.whenComplete((r, e) -> completed(e instanceof CancellationException));
        if (isEnded()) {
            // ended as it registered, because the executor closed meanwhile: the sweeper claimed
            // it, though its completer may not have completed the result yet
            return result;
        }
        try {
            threads.start(() -> run(chain, request, observed));
        } catch (Throwable e) {
            fail(e);
        }
        return result;
    }

    /**
     * @return whether the request was cancelled, or its outcome claimed
     */
    private boolean isEnded() {
        return result.isDone() || deadline.isEnded();
    }

    private void run(InterceptorChain chain, GraphQLRequest request, @Nullable Map<Object, Object> observed) {
        if (isEnded()) {
            // claimed, or cancelled, before its thread started
            return;
        }
        CompletionStage<ExecutionResult> stage;
        try {
            stage = chain.chain(request, threads, observed);
        } catch (Throwable e) {
            fail(e);
            return;
        }
        chained = stage;
        if (isEnded()) {
            // timed out or cancelled while the chain started
            ExecutionResults.cancelQuietly(stage);
        }
        stage.whenComplete(this::complete);
    }

    /**
     * Completes the result with the outcome of the chain, which is claimed first: once the sweeper
     * has claimed the request, the sweeper completes the result, and the outcome of the chain is
     * dropped.
     */
    private void complete(@Nullable ExecutionResult executionResult, @Nullable Throwable error) {
        if (deadline.complete()) {
            ExecutionResults.deliver(result, executionResult, error);
        } else if (error == null) {
            ExecutionResults.discard(executionResult);
        }
    }

    private void fail(Throwable error) {
        if (deadline.complete()) {
            result.completeExceptionally(error);
        }
    }

    /**
     * Timing out, or cancelling the result, for example because the client went away, cancels the
     * interceptor, the customizer or the execution in progress, and then interrupts the request's
     * threads, e.g. a data fetcher blocked on I/O: GraphQL Java starts no further data fetcher of a
     * cancelled execution.
     */
    private void completed(boolean cancelled) {
        if (cancelled) {
            // claimed, so that the sweeper leaves the request alone
            deadline.complete();
        }
        // the sweeper no longer holds the result
        deadline.done();
        if (cancelled || deadline.isEnded()) {
            threads.stop();
            CompletionStage<ExecutionResult> stage = chained;
            if (stage != null) {
                ExecutionResults.cancelQuietly(stage);
            }
            threads.interrupt();
        }
    }
}
