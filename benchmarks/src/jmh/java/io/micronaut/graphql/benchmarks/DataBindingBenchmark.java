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

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Measures hot-path data binding overhead for property fetching ({@code MicronautBeanPropertyDataFetcher})
 * and input argument conversion ({@code InputConverter}) compared with hand-written resolvers.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(value = 3, jvmArgsAppend = {"-Xms1g", "-Xmx1g"})
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 5, time = 2)
public class DataBindingBenchmark {

    private static final String PROPERTY_FETCH_QUERY = "{ books(first: 100) { id title pages } }";
    private static final String INPUT_CONVERSION_QUERY = "query Count($filter: BookFilter!) { countBooks(filter: $filter) }";
    private static final Map<String, Object> INPUT_VARIABLES = Map.of(
            "filter", Map.of(
                    "prefix", "Book 1",
                    "minPages", 150,
                    "tags", List.of("fiction", "scifi")
            )
    );

    @Param({"schema-first", "hand-written"})
    String style;

    private ApplicationContext context;
    private GraphQLExecutor executor;

    @Setup
    public void setup() {
        context = Apps.start(style, Map.of());
        executor = context.getBean(GraphQLExecutor.class);
        ExecutionResult propsResult = fetchProperties();
        if (!(propsResult.getData() instanceof Map<?, ?> data) || !(data.get("books") instanceof List<?> books) || books.size() != 100) {
            throw new IllegalStateException("Unexpected books result: " + propsResult.getData());
        }
        Apps.check("inputConversion", convertInput(), Map.of("countBooks", 100));
    }

    @TearDown
    public void tearDown() {
        context.close();
    }

    @Benchmark
    public ExecutionResult fetchProperties() {
        return Apps.execute(executor, PROPERTY_FETCH_QUERY);
    }

    @Benchmark
    public ExecutionResult convertInput() {
        return Apps.ok(executor.execute(GraphQLRequest.builder(INPUT_CONVERSION_QUERY)
                .variables(INPUT_VARIABLES)
                .build()).toCompletableFuture().join());
    }
}
