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
package io.micronaut.graphql.test;

import graphql.ExecutionResult;
import io.micronaut.core.annotation.Internal;
import io.micronaut.graphql.GraphQLExecutor;
import io.micronaut.graphql.GraphQLRequest;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * Runs requests in process, with the {@link GraphQLExecutor}: through the interceptors and the
 * instrumentation of the application, but not its HTTP layer.
 *
 * @since 6.0.0
 */
@Internal
final class ExecutorGraphQLTransport implements GraphQLTransport {

    private final GraphQLExecutor executor;

    ExecutorGraphQLTransport(GraphQLExecutor executor) {
        this.executor = executor;
    }

    @Override
    public CompletionStage<Map<String, Object>> execute(GraphQLRequest request) {
        return specification(executor.execute(request));
    }

    @Override
    public Publisher<Map<String, Object>> executeSubscription(GraphQLRequest request) {
        return Mono.fromCompletionStage(() -> executor.execute(request))
            .flatMapMany(result -> result.getData() instanceof Publisher<?> events
                // each event of a subscription is an execution result
                ? Flux.from(events).map(event -> ((ExecutionResult) event).toSpecification())
                : Flux.just(result.toSpecification()));
    }

    /**
     * Converts the result of an execution into the response, so that cancelling the response, as
     * the tester does when no response comes in time, cancels the execution too: cancelling a
     * stage made with {@code thenApply} does not cancel the stage it was made from.
     */
    private static CompletionStage<Map<String, Object>> specification(CompletionStage<ExecutionResult> execution) {
        CompletableFuture<Map<String, Object>> response = execution.thenApply(ExecutionResult::toSpecification).toCompletableFuture();
        response.whenComplete((result, error) -> {
            if (error instanceof CancellationException) {
                try {
                    execution.toCompletableFuture().cancel(true);
                } catch (UnsupportedOperationException ignored) {
                    // an execution that cannot be cancelled
                }
            }
        });
        return response;
    }
}
