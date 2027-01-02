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
import org.openjdk.jmh.annotations.Warmup;

import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Does the same API cost more, to build or per query, schema first or code first? Both are bound
 * by the annotation processor, which, code first, also generates the SDL, and both build their
 * type definitions from the class generated for their module, without parsing SDL at runtime.
 * {@code hand-written} is the schema-first SDL wired with {@code DataFetcher}s, as a baseline
 * without annotated resolvers, which parses the SDL every time it builds.
 *
 * <ul>
 *     <li>{@code buildGraphQL}: a new {@link GraphQL} bean, in a warm JVM: the type definitions,
 *     from the generated class or, {@code hand-written}, by reading and parsing the SDL, then
 *     binding the resolvers, building the executable schema, and the bean listener that adds the
 *     instrumentation and the document cache. {@link StartupBenchmark} measures a cold JVM.</li>
 *     <li>{@code query}: the query of {@link ResolverBindingBenchmark}, through the executor.</li>
 * </ul>
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(value = 3, jvmArgsAppend = {"-Xms1g", "-Xmx1g"})
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 5, time = 2)
public class SchemaStyleBenchmark {

    @Param({Apps.SCHEMA_FIRST, Apps.CODE_FIRST, Apps.HAND_WRITTEN})
    String style;

    private ApplicationContext context;
    private GraphQLExecutor executor;

    @Setup
    public void setup() {
        context = Apps.start(style, Map.of());
        executor = context.getBean(GraphQLExecutor.class);
        Apps.check(style, query(), Queries.resolversData());
        GraphQL built = buildGraphQL();
        if (built == context.getBean(GraphQL.class)) {
            throw new IllegalStateException("createBean returned the singleton GraphQL bean");
        }
        // the bean listener ran on the new bean
        Apps.checkDocumentCache(built, true);
        Apps.check(style + ", built again", Apps.execute(built, Queries.TRIVIAL), Queries.trivialData());
    }

    @TearDown
    public void tearDown() {
        context.close();
    }

    @Benchmark
    public GraphQL buildGraphQL() {
        return context.createBean(GraphQL.class);
    }

    @Benchmark
    public ExecutionResult query() {
        return Apps.execute(executor, Queries.RESOLVERS);
    }
}
