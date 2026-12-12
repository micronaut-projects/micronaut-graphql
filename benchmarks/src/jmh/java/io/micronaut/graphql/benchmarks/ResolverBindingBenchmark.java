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
import io.micronaut.context.ApplicationContext;
import io.micronaut.graphql.GraphQLExecutor;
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

import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * What do annotated resolvers, bound when the application compiles, cost per query compared
 * with the same schema wired by hand with {@code DataFetcher}s and {@code DataLoader}s? The query
 * reads 100 books: a root {@code @Query} with an argument, bean properties, a {@code @Field}
 * method with an argument on each book, and a {@code @Batched} field.
 *
 * <ul>
 *     <li>{@code annotated}: the {@code @GraphQLApi} bean, its methods run on the calling thread
 *     ({@code graphql.schema.offload-blocking: false}).</li>
 *     <li>{@code annotated-offload}: the same with the default configuration, which runs each
 *     resolver method that blocks on the blocking executor: the cost of that default.</li>
 *     <li>{@code hand-written}: {@code DataFetcher} lambdas and a {@code DataLoaderRegistrar}.</li>
 * </ul>
 *
 * All three go through the {@link GraphQLExecutor}, which gives the request its data loaders.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(value = 3, jvmArgsAppend = {"-Xms1g", "-Xmx1g"})
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 5, time = 2)
public class ResolverBindingBenchmark {

    @Param({"annotated", "annotated-offload", "hand-written"})
    String binding;

    private ApplicationContext context;
    private GraphQLExecutor executor;

    @Setup
    public void setup() {
        context = switch (binding) {
            case "annotated" -> Apps.start(Apps.SCHEMA_FIRST, Map.of());
            case "annotated-offload" -> Apps.start(Apps.SCHEMA_FIRST, Map.of("graphql.schema.offload-blocking", true));
            case "hand-written" -> Apps.start(Apps.HAND_WRITTEN, Map.of());
            default -> throw new IllegalArgumentException(binding);
        };
        executor = context.getBean(GraphQLExecutor.class);
        Apps.check(binding, query(), Queries.resolversData());
    }

    @TearDown
    public void tearDown() {
        context.close();
    }

    @Benchmark
    public ExecutionResult query() {
        return Apps.execute(executor, Queries.RESOLVERS);
    }
}
