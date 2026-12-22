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
import graphql.incremental.DelayedIncrementalPartialResult;
import graphql.incremental.IncrementalExecutionResult;
import io.micronaut.core.annotation.Internal;
import io.micronaut.graphql.GraphQLConfiguration;
import io.micronaut.graphql.GraphQLExecutor;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.graphql.IncrementalResults;
import io.micronaut.graphql.StreamErrors;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.context.ServerRequestContext;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.security.Principal;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/**
 * Runs requests in process, with the {@link GraphQLExecutor}: through the interceptors and the
 * instrumentation of the application, but not its HTTP layer.
 *
 * <p>A request with headers, or run as a user, is given an HTTP request that carries the headers
 * and whose principal is the user, a {@code POST} to {@value GraphQLConfiguration#DEFAULT_PATH}
 * that is not sent anywhere, so that the interceptors, the execution input customizers, the
 * resolvers and the roles resolver of access annotations read them as they read those of a
 * request that came over HTTP. A request without headers or a user has no HTTP request, as one
 * executed programmatically has not.</p>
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
    public CompletionStage<Map<String, Object>> execute(GraphQLRequest request, Map<String, String> headers) {
        GraphQLRequest simulated = simulate(request, headers, null);
        return specification(inRequestContext(simulated, () -> executor.execute(simulated)));
    }

    @Override
    public CompletionStage<Map<String, Object>> execute(GraphQLRequest request, Map<String, String> headers, Principal user) {
        GraphQLRequest simulated = simulate(request, headers, user);
        return specification(inRequestContext(simulated, () -> executor.execute(simulated)));
    }

    @Override
    public Publisher<Map<String, Object>> executeSubscription(GraphQLRequest request) {
        return subscription(request);
    }

    @Override
    public Publisher<Map<String, Object>> executeSubscription(GraphQLRequest request, Map<String, String> headers) {
        return subscription(simulate(request, headers, null));
    }

    @Override
    public Publisher<Map<String, Object>> executeSubscription(GraphQLRequest request, Map<String, String> headers, Principal user) {
        return subscription(simulate(request, headers, user));
    }

    @Override
    public Publisher<Map<String, Object>> executeIncremental(GraphQLRequest request, Map<String, String> headers) {
        return subscription(simulate(request, headers, null));
    }

    @Override
    public Publisher<Map<String, Object>> executeIncremental(GraphQLRequest request, Map<String, String> headers, Principal user) {
        return subscription(simulate(request, headers, user));
    }

    private Publisher<Map<String, Object>> subscription(GraphQLRequest request) {
        return Mono.fromCompletionStage(() -> inRequestContext(request, () -> executor.execute(request)))
            .flatMapMany(ExecutorGraphQLTransport::results);
    }

    private static Flux<Map<String, Object>> results(ExecutionResult result) {
        if (result instanceof IncrementalExecutionResult incremental) {
            // the initial result, then the payload of each deferred fragment; taking only the
            // initial result cancels the payloads, the execution, and releases the registry
            return IncrementalResults.stream(incremental, IncrementalExecutionResult::toSpecification,
                DelayedIncrementalPartialResult::toSpecification);
        }
        return result.getData() instanceof Publisher<?> events
            // each event of a subscription is an execution result
            ? Flux.from(events).map(event -> StreamErrors.signalled(() -> ((ExecutionResult) event).toSpecification()))
            : Flux.just(result.toSpecification());
    }

    /**
     * Gives a request the HTTP request it would have come with: one that carries the headers, and
     * whose principal is the user, as the security filter of the application would have made it.
     *
     * @param request the request
     * @param headers its headers
     * @param user    its user, if any
     * @return the request, with an HTTP request and response if it has headers or a user
     */
    private static GraphQLRequest simulate(GraphQLRequest request, Map<String, String> headers, @Nullable Principal user) {
        if (headers.isEmpty() && user == null) {
            return request;
        }
        MutableHttpRequest<?> httpRequest = HttpRequest.POST(GraphQLConfiguration.DEFAULT_PATH, null)
            .contentType(MediaType.APPLICATION_JSON_TYPE);
        headers.forEach(httpRequest::header);
        if (user != null) {
            httpRequest.setUserPrincipal(user);
        }
        return request.mutate()
            .httpRequest(httpRequest)
            .httpResponse(HttpResponse.ok())
            .build();
    }

    /**
     * Runs an execution with the request's HTTP request, if it has one, as the current request, as
     * the HTTP layer would, for code that looks it up with {@link ServerRequestContext}.
     */
    private static <T> T inRequestContext(GraphQLRequest request, Supplier<T> execution) {
        HttpRequest<?> httpRequest = request.getHttpRequest();
        return httpRequest == null ? execution.get() : ServerRequestContext.with(httpRequest, execution);
    }

    /**
     * Converts the result of an execution into the response, so that cancelling the response, as
     * the tester does when no response comes in time, cancels the execution too: cancelling a
     * stage made with {@code thenApply} does not cancel the stage it was made from.
     */
    private static CompletionStage<Map<String, Object>> specification(CompletionStage<ExecutionResult> execution) {
        // a future of the tester's own, as the stage of an executor need not support
        // toCompletableFuture(), nor give a stage that does
        CompletableFuture<Map<String, Object>> response = new CompletableFuture<>();
        execution.whenComplete((result, error) -> {
            if (error != null) {
                response.completeExceptionally(error);
                return;
            }
            try {
                response.complete(result.toSpecification());
            } catch (Throwable e) {
                // an error too, such as an AssertionError, which would otherwise be recorded only
                // on the stage that whenComplete returns, and the tester would wait for nothing
                response.completeExceptionally(e);
            }
        });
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
