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
import graphql.language.OperationDefinition;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.propagation.PropagatedContext;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/**
 * Passes each request through the interceptors, and to its execution after the last.
 *
 * @since 6.0.0
 */
@Internal
final class InterceptorChain {

    private final List<GraphQLInterceptor> interceptors;
    private final GraphQLExecutionConfiguration configuration;
    private final GraphQLErrorMapper errorMapper;
    private final Execution execution;

    /**
     * @param interceptors  the interceptors, in the order that they are called in
     * @param configuration the execution configuration
     * @param errorMapper   gives the errors of an interceptor a code
     * @param execution     executes the requests that the last interceptor passes on
     */
    InterceptorChain(List<GraphQLInterceptor> interceptors, GraphQLExecutionConfiguration configuration,
                     GraphQLErrorMapper errorMapper, Execution execution) {
        this.interceptors = interceptors;
        this.configuration = configuration;
        this.errorMapper = errorMapper;
        this.execution = execution;
    }

    /**
     * @param request  the request
     * @param threads  the threads that the request runs on, if it has a deadline
     * @param observed what the observers of the request put into the context of its execution
     * @return the result of the request, which cancelling cancels the interceptors and the
     * execution in progress
     */
    CompletionStage<ExecutionResult> chain(GraphQLRequest request, @Nullable OwnThreads threads,
                                           @Nullable Map<Object, Object> observed) {
        if (interceptors.isEmpty() && !IncrementalResults.areAccepted(request, configuration)) {
            // nothing to track: no interceptor proceeds, and the result, that of the only
            // execution, has no incremental payloads
            return proceed(0, request, request.getAllowedOperations(), null, null, threads, observed);
        }
        // an interceptor may return a stage that depends on the one that Chain.proceed returned,
        // e.g. with thenApply, which cancelling does not cancel: cancelling the result cancels
        // every stage that Chain.proceed returned as well, and stops one it has not yet returned
        Proceeded proceeded = interceptors.isEmpty() ? null : new Proceeded();
        PendingPayloads pending = new PendingPayloads();
        PropagatedContext propagatedContext = PropagatedContext.getOrEmpty();
        CompletionStage<ExecutionResult> stage = proceed(0, request, request.getAllowedOperations(), proceeded, pending, threads, observed);
        // the incremental payloads that the result does not deliver, which an interceptor dropped,
        // are discarded: their execution is cancelled and their registry released
        CompletableFuture<ExecutionResult> delivered = new CompletableFuture<>();
        stage.whenComplete((result, error) -> deliver(delivered, pending, result, error));
        // cancelling the result cancels the request, and discards the payloads of its executions
        delivered.whenComplete((result, error) -> {
            if (error instanceof CancellationException) {
                ContextCleanup.run(propagatedContext, () -> {
                    ExecutionResults.cancelQuietly(stage);
                    if (proceeded != null) {
                        proceeded.cancel();
                    }
                    pending.discardUnlessDelivered(null);
                });
            }
        });
        return delivered;
    }

    /**
     * Completes the result of a request with that of the first interceptor, and discards what it
     * does not deliver.
     */
    private void deliver(CompletableFuture<ExecutionResult> delivered, PendingPayloads pending,
                         @Nullable ExecutionResult result, @Nullable Throwable error) {
        if (error != null || delivered.isDone()) {
            // failed, or cancelled by the caller: nothing is delivered
            pending.discardUnlessDelivered(null);
            if (error != null) {
                delivered.completeExceptionally(error);
            } else {
                ExecutionResults.discard(result);
            }
            return;
        }
        try {
            // an interceptor may answer with errors of its own, which no execution mapped
            ExecutionResults.deliver(delivered, pending.deliver(result == null ? null : errorMapper.withCodeExtension(result)), null);
        } catch (RuntimeException | Error e) {
            pending.discardUnlessDelivered(null);
            delivered.completeExceptionally(e);
        }
    }

    /**
     * Passes a request to the next interceptor, or executes it after the last. The operation
     * types a request may execute can only narrow along the chain: an interceptor that passes on
     * a request of its own, built without {@link GraphQLRequest#mutate()}, keeps the restriction
     * of the request it received, such as the query-only restriction of a GET request. The rest of
     * the chain runs in the context that the interceptor was called in, on whatever thread it
     * proceeds, see {@link InterceptorContext}.
     */
    private CompletionStage<ExecutionResult> proceed(int index, GraphQLRequest request, Set<OperationDefinition.Operation> allowed,
                                                     @Nullable Proceeded proceeded, @Nullable PendingPayloads pending,
                                                     @Nullable OwnThreads threads, @Nullable Map<Object, Object> observed) {
        GraphQLRequest restricted;
        try {
            restricted = restrict(request, allowed);
        } catch (Throwable e) {
            return CompletableFuture.failedFuture(e);
        }
        if (restricted == null) {
            return CompletableFuture.completedFuture(errorMapper.notExecutedResult(GraphQLErrorType.OPERATION_NOT_ALLOWED,
                    "This request cannot execute any operation"));
        }
        if (index == interceptors.size()) {
            return execution.execute(restricted, pending, threads, observed);
        }
        Set<OperationDefinition.Operation> restrictedOperations = restricted.getAllowedOperations();
        InterceptorContext context = new InterceptorContext();
        try {
            return interceptors.get(index).intercept(restricted, next -> {
                if (proceeded == null) {
                    return context.proceed(() -> proceed(index + 1, next, restrictedOperations, null, pending, threads, observed));
                }
                if (proceeded.isCancelled()) {
                    // the result was cancelled before the interceptor proceeded
                    return CompletableFuture.failedFuture(new CancellationException("The operation was cancelled"));
                }
                CompletionStage<ExecutionResult> stage = context.proceed(
                        () -> proceed(index + 1, next, restrictedOperations, proceeded, pending, threads, observed));
                proceeded.add(stage);
                return stage;
            });
        } catch (Throwable e) {
            return CompletableFuture.failedFuture(e);
        } finally {
            context.returned = true;
        }
    }

    /**
     * @return the request, allowed only the operation types that both it and {@code allowed}
     * allow, or {@code null} when they have none in common
     */
    private static @Nullable GraphQLRequest restrict(GraphQLRequest request, Set<OperationDefinition.Operation> allowed) {
        Set<OperationDefinition.Operation> requested = request.getAllowedOperations();
        if (allowed.containsAll(requested)) {
            return request;
        }
        EnumSet<OperationDefinition.Operation> intersection = EnumSet.copyOf(requested);
        intersection.retainAll(allowed);
        return intersection.isEmpty() ? null : request.mutate().allowedOperations(intersection).build();
    }

    /**
     * Executes a request that the last interceptor passed on.
     */
    @FunctionalInterface
    interface Execution {

        /**
         * @param request  the request
         * @param pending  holds the incremental payloads or the events that the result delivers, if
         *                 an interceptor may drop them
         * @param threads  the threads that the request runs on, if it has a deadline
         * @param observed what the observers of the request put into the context of its execution
         * @return the result
         */
        CompletionStage<ExecutionResult> execute(GraphQLRequest request, @Nullable PendingPayloads pending,
                                                 @Nullable OwnThreads threads, @Nullable Map<Object, Object> observed);
    }

    /**
     * The context that an interceptor was called in, for the rest of the chain. An interceptor that
     * waits for a value proceeds on the thread that completes it, which runs in no context, or in
     * that of whatever else it serves, such as another request.
     */
    private static final class InterceptorContext {
        private final PropagatedContext called = PropagatedContext.getOrEmpty();
        private final Thread caller = Thread.currentThread();
        /**
         * Whether the interceptor returned. Only the thread that called it reads and writes it.
         */
        private boolean returned;

        CompletionStage<ExecutionResult> proceed(Supplier<CompletionStage<ExecutionResult>> next) {
            PropagatedContext current = PropagatedContext.getOrEmpty();
            // the interceptor chose the context that it proceeds in before it returns, and one
            // that has every element of its own later: it added the others
            boolean chosen = Thread.currentThread() == caller && !returned
                    || current.getAllElements().containsAll(called.getAllElements());
            return chosen ? next.get() : called.propagate(next);
        }
    }

    /**
     * The stages that {@link GraphQLInterceptor.Chain#proceed} returned for one request, which
     * cancelling its result cancels.
     */
    private static final class Proceeded {
        private final List<CompletionStage<?>> stages = new ArrayList<>(2);
        private boolean cancelled;

        synchronized boolean isCancelled() {
            return cancelled;
        }

        void add(CompletionStage<?> stage) {
            synchronized (this) {
                if (!cancelled) {
                    stages.add(stage);
                    return;
                }
            }
            // cancelled while the stage was started
            ExecutionResults.cancelQuietly(stage);
        }

        void cancel() {
            List<CompletionStage<?>> started;
            synchronized (this) {
                cancelled = true;
                started = new ArrayList<>(stages);
                stages.clear();
            }
            for (CompletionStage<?> stage : started) {
                ExecutionResults.cancelQuietly(stage);
            }
        }
    }
}
