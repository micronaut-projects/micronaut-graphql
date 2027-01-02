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
import io.micronaut.context.ApplicationContext;
import io.micronaut.graphql.GraphQLExecutor;
import io.micronaut.graphql.GraphQLRequest;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * How long from a cold JVM to the first result, schema first, code first or wired by hand? Each
 * fork starts an application context, builds the {@code GraphQL} bean and executes the query of
 * {@link ResolverBindingBenchmark} once. Only the first invocation of a fork is cold, so the
 * benchmark runs one invocation per fork, in many forks. The context's own startup is the same for
 * the three, so the differences are those of the GraphQL bean.
 *
 * <p>The score ends when the first result arrives. There is no {@code @Setup} check, which would
 * warm the JVM up: the {@code @TearDown} of each invocation, which is not timed, checks the result
 * against the expected data, failing the run if it differs, checks that an annotated API built its
 * schema from the class that the processor generated for its module, and closes the context.</p>
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.SingleShotTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Fork(value = 20, jvmArgsAppend = {"-Xms1g", "-Xmx1g"})
@Warmup(iterations = 0)
@Measurement(iterations = 1)
public class StartupBenchmark {

    @Param({Apps.SCHEMA_FIRST, Apps.CODE_FIRST, Apps.HAND_WRITTEN})
    String style;

    private ApplicationContext context;
    private ExecutionResult result;

    @Benchmark
    public ExecutionResult firstQuery() {
        context = Apps.start(style, Map.of());
        result = context.getBean(GraphQLExecutor.class)
                .execute(GraphQLRequest.builder(Queries.RESOLVERS).build())
                .toCompletableFuture()
                .join();
        return result;
    }

    @TearDown(Level.Invocation)
    public void checkAndClose() {
        try {
            if (result == null) {
                throw new IllegalStateException("The invocation returned no result");
            }
            Apps.check(style, Apps.ok(result), Queries.resolversData());
            Apps.checkGenerated(style, context.getBean(GraphQL.class));
        } finally {
            result = null;
            if (context != null) {
                context.close();
                context = null;
            }
        }
    }
}
