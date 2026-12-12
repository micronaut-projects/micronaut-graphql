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
package io.micronaut.graphql.benchmarks;

import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.language.OperationDefinition;
import io.micronaut.context.ApplicationContext;
import io.micronaut.graphql.GraphQLExecutor;
import io.micronaut.graphql.GraphQLInterceptor;
import io.micronaut.graphql.GraphQLRequest;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * What does {@link GraphQLExecutor} add to a query, over calling {@link GraphQL#executeAsync}
 * on the same {@code GraphQL} bean?
 *
 * <ul>
 *     <li>{@code executor}: the default configuration, which has no interceptor and no timeout,
 *     with a request that allows every operation type, so that the executor neither restricts the
 *     operation types nor schedules a timeout. It builds the execution input and its context,
 *     gives the request a data loader registry (the application has {@code @Batched} fields, so it
 *     does) and maps errors.</li>
 *     <li>{@code executorWithPolicies}: the same, with what an application commonly adds: an
 *     interceptor (one that passes the request on), a timeout ({@code graphql.execution.timeout})
 *     that the executor schedules for each request, and a request restricted to queries, as a
 *     {@code GET} request is, which the executor enforces on the operation it executes.</li>
 *     <li>{@code graphQLExecuteAsync}: the bean, called directly.</li>
 * </ul>
 *
 * All three use the bean's document cache, which {@link DocumentCacheBenchmark} measures.
 *
 * <p>{@code failing} runs a field that throws, so that both paths build an error and the executor
 * maps it. The exception is an expected one, whose message the configuration shows
 * ({@code graphql.execution.errors.show-messages-for}). The executor also logs an unexpected
 * exception at {@code ERROR}, with its stack trace: that costs what the application's appender
 * costs, and is not measured.</p>
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(value = 3, jvmArgsAppend = {"-Xms1g", "-Xmx1g"})
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 5, time = 2)
public class ExecutorOverheadBenchmark {

    @Param({"trivial", "nested", "failing"})
    String query;

    /**
     * The policies of {@code executorWithPolicies}: {@code all} of them, or one alone
     * ({@code interceptor}, {@code timeout} or {@code restriction}), to tell their costs apart
     * with {@code -p policies=timeout}.
     */
    @Param({"all"})
    String policies;

    private ApplicationContext context;
    private GraphQLExecutor executor;
    private ApplicationContext policiesContext;
    private GraphQLExecutor policiesExecutor;
    private GraphQL graphQL;
    private String document;
    private int errors;
    private boolean restricted;

    @Setup
    public void setup() {
        if (!List.of("all", "interceptor", "timeout", "restriction").contains(policies)) {
            throw new IllegalArgumentException("Unknown policies " + policies + ": use all, interceptor, timeout or restriction");
        }
        Map<String, Object> configuration = Map.of(
                "graphql.execution.errors.show-messages-for", List.of(IllegalStateException.class.getName()));
        context = Apps.start(Apps.SCHEMA_FIRST, configuration);
        executor = context.getBean(GraphQLExecutor.class);
        Map<String, Object> policies = new HashMap<>(configuration);
        if (applies("interceptor")) {
            policies.put(PassThroughInterceptor.PROPERTY, true);
        }
        if (applies("timeout")) {
            policies.put("graphql.execution.timeout", "30s");
        }
        policiesContext = Apps.start(Apps.SCHEMA_FIRST, policies);
        policiesExecutor = policiesContext.getBean(GraphQLExecutor.class);
        checkInterceptors(context, 0);
        checkInterceptors(policiesContext, applies("interceptor") ? 1 : 0);
        graphQL = context.getBean(GraphQL.class);
        Object expected = switch (query) {
            case "trivial" -> Queries.trivialData();
            case "nested" -> Queries.nestedData();
            case "failing" -> Queries.failingData();
            default -> throw new IllegalArgumentException(query);
        };
        document = switch (query) {
            case "trivial" -> Queries.TRIVIAL;
            case "nested" -> Queries.NESTED;
            default -> Queries.FAILING;
        };
        errors = "failing".equals(query) ? 1 : 0;
        restricted = applies("restriction");
        Apps.check("The executor", check(executor()), expected);
        Apps.check("The executor with policies", check(executorWithPolicies()), expected);
        Apps.check("GraphQL.executeAsync", check(graphQLExecuteAsync()), expected);
        if (errors > 0) {
            // the executor mapped the error, without logging it
            for (ExecutionResult result : List.of(executor(), executorWithPolicies())) {
                String message = result.getErrors().get(0).getMessage();
                if (!"Failing on purpose".equals(message)) {
                    throw new IllegalStateException("The executor mapped the error to " + message);
                }
            }
        }
    }

    @TearDown
    public void tearDown() {
        context.close();
        policiesContext.close();
    }

    @Benchmark
    public ExecutionResult executor() {
        return check(executor.execute(GraphQLRequest.builder(document).build()).toCompletableFuture().join());
    }

    @Benchmark
    public ExecutionResult executorWithPolicies() {
        GraphQLRequest request = restricted
                ? GraphQLRequest.builder(document).allowedOperations(EnumSet.of(OperationDefinition.Operation.QUERY)).build()
                : GraphQLRequest.builder(document).build();
        return check(policiesExecutor.execute(request).toCompletableFuture().join());
    }

    @Benchmark
    public ExecutionResult graphQLExecuteAsync() {
        return check(graphQL.executeAsync(builder -> builder.query(document)).join());
    }

    private static void checkInterceptors(ApplicationContext context, int expected) {
        int interceptors = context.getBeansOfType(GraphQLInterceptor.class).size();
        if (interceptors != expected) {
            throw new IllegalStateException("The context has " + interceptors + " interceptors, expected " + expected);
        }
    }

    private ExecutionResult check(ExecutionResult result) {
        if (result.getErrors().size() != errors) {
            throw new IllegalStateException("Expected " + errors + " errors, got " + result.getErrors());
        }
        return result;
    }

    private boolean applies(String policy) {
        return "all".equals(policies) || policy.equals(policies);
    }
}
