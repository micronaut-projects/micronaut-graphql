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
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;

import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * What does the document cache ({@code graphql.execution.document-cache.enabled}) save on a
 * repeated query? With it on, a document is parsed and validated once; with it off, on every
 * request. The difference is the cost of parsing and validation, which grows with the size of the
 * document rather than of the data. The {@code large} query runs {@code Queries.LARGE}: many
 * aliased fields, named fragments and nested lists of books, which return little data. Read the
 * cache timings against that document.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(value = 3, jvmArgsAppend = {"-Xms1g", "-Xmx1g"})
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 5, time = 2)
public class DocumentCacheBenchmark {

    @Param({"true", "false"})
    boolean cache;

    @Param({"trivial", "nested", "large"})
    String query;

    private ApplicationContext context;
    private GraphQLExecutor executor;
    private String document;

    @Setup
    public void setup() {
        context = Apps.start(Apps.SCHEMA_FIRST, Map.of("graphql.execution.document-cache.enabled", cache));
        executor = context.getBean(GraphQLExecutor.class);
        Apps.checkDocumentCache(context.getBean(GraphQL.class), cache);
        document = switch (query) {
            case "trivial" -> Queries.TRIVIAL;
            case "nested" -> Queries.NESTED;
            case "large" -> Queries.LARGE;
            default -> throw new IllegalArgumentException(query);
        };
        Object expected = switch (query) {
            case "trivial" -> Queries.trivialData();
            case "nested" -> Queries.nestedData();
            default -> Queries.largeData();
        };
        Apps.check(query, execute(), expected);
    }

    @TearDown
    public void tearDown() {
        context.close();
    }

    @Benchmark
    public ExecutionResult execute() {
        return Apps.execute(executor, document);
    }

    /**
     * Multi-threaded variant to exercise concurrent document cache reads and writes.
     *
     * @return the execution result
     */
    @Benchmark
    @Threads(4)
    public ExecutionResult executeContended() {
        return Apps.execute(executor, document);
    }
}
