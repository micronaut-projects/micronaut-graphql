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
import graphql.incremental.IncrementalExecutionResult;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscription;
import reactor.core.publisher.BaseSubscriber;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Future;

/**
 * Releases the results of operations that are not delivered.
 *
 * @since 6.0.0
 */
@Internal
public final class ExecutionResults {

    private ExecutionResults() {
    }

    /**
     * Releases a result that no one will receive, such as that of an operation whose client left
     * as it completed. The events of a subscription, or the incremental payloads of an operation
     * that defers fragments, are subscribed to and cancelled at once, which is the only way to tell
     * their source that they are not wanted: it cancels the execution and releases its registry.
     *
     * @param result the result
     */
    public static void discard(@Nullable ExecutionResult result) {
        if (result instanceof IncrementalExecutionResult incremental && incremental.getIncrementalItemPublisher() != null) {
            cancelUnsubscribed(incremental.getIncrementalItemPublisher());
        } else if (result != null && result.isDataPresent() && result.getData() instanceof Publisher<?> events) {
            cancelUnsubscribed(events);
        }
    }

    /**
     * Subscribes to a publisher that no one has subscribed to and cancels it at once, so that its
     * hooks run.
     *
     * @param publisher the events or the payloads
     */
    static void cancelUnsubscribed(Publisher<?> publisher) {
        publisher.subscribe(new BaseSubscriber<Object>() {
            @Override
            protected void hookOnSubscribe(Subscription subscription) {
                subscription.cancel();
            }

            @Override
            protected void hookOnError(Throwable throwable) {
                // no one is told of the failure of what is not delivered
            }
        });
    }

    /**
     * Completes the result of a request, or, if it was completed already, for example cancelled
     * the moment the execution finished, discards what no one will receive.
     */
    static void deliver(CompletableFuture<ExecutionResult> future, @Nullable ExecutionResult value, @Nullable Throwable error) {
        if (error != null) {
            future.completeExceptionally(error);
        } else if (!future.complete(value)) {
            discard(value);
        }
    }

    /**
     * Cancels what gives a result, if it can be cancelled.
     *
     * @param stage the stage of the result
     */
    static void cancelQuietly(CompletionStage<?> stage) {
        try {
            if (stage instanceof Future<?> future) {
                future.cancel(false);
            } else {
                stage.toCompletableFuture().cancel(false);
            }
        } catch (UnsupportedOperationException e) {
            // a stage that cannot be cancelled
        }
    }
}
