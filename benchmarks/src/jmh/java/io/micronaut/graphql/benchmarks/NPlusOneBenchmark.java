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
import io.micronaut.graphql.benchmarks.schemafirst.Library;
import org.openjdk.jmh.annotations.AuxCounters;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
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
 * What does {@code @Batched} save on the N+1 problem? 100 authors, each with a list of books,
 * resolved either by a {@code @Batched} method, called once for the 100 authors, or by a
 * per-author {@code @Field} method, called 100 times. Each call stands for a backend call, which
 * costs {@code callCost} {@code Blackhole.consumeCPU} tokens: with {@code 0}, the result is the
 * overhead of the data loader itself; with more, what batching saves when calls are not free.
 *
 * <p>Every query checks that it made exactly the expected number of backend calls (1 or 100), and
 * the {@code backendCalls} and {@code queries} counters report them: their ratio is the number of
 * calls per query.</p>
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(value = 3, jvmArgsAppend = {"-Xms1g", "-Xmx1g"})
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 5, time = 2)
public class NPlusOneBenchmark {

    @Param({"batched", "naive"})
    String resolver;

    @Param({"0", "10000"})
    long callCost;

    private ApplicationContext context;
    private GraphQLExecutor executor;
    private String document;
    private long callsPerQuery;

    /**
     * The backend calls and queries of an iteration.
     */
    @State(Scope.Thread)
    @AuxCounters(AuxCounters.Type.EVENTS)
    public static class Calls {

        public long backendCalls;
        public long queries;

        @Setup(Level.Iteration)
        public void reset() {
            backendCalls = 0;
            queries = 0;
        }
    }

    @Setup
    public void setup() {
        context = Apps.start(Apps.SCHEMA_FIRST, Map.of());
        executor = context.getBean(GraphQLExecutor.class);
        String field = "batched".equals(resolver) ? "books" : "booksNaive";
        document = Queries.authorsWithBooks(field);
        callsPerQuery = "batched".equals(resolver) ? 1 : 100;
        Library.setCallCost(callCost);
        long before = Library.backendCalls();
        Apps.check(resolver, Apps.execute(executor, document), Queries.authorsWithBooksData(field));
        long calls = Library.backendCalls() - before;
        if (calls != callsPerQuery) {
            throw new IllegalStateException(resolver + " made " + calls + " backend calls, expected " + callsPerQuery);
        }
    }

    @TearDown
    public void tearDown() {
        Library.setCallCost(0);
        context.close();
    }

    @Benchmark
    public ExecutionResult query(Calls calls) {
        long before = Library.backendCalls();
        ExecutionResult result = Apps.execute(executor, document);
        long made = Library.backendCalls() - before;
        if (made != callsPerQuery) {
            throw new IllegalStateException(resolver + " made " + made + " backend calls, expected " + callsPerQuery);
        }
        calls.backendCalls += made;
        calls.queries++;
        return result;
    }
}
