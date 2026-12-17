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
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Requires;
import io.micronaut.graphql.GraphQLExecutor;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.graphql.micrometer.GraphQLMetrics;
import io.micronaut.graphql.security.GraphQLRolesResolver;
import jakarta.inject.Singleton;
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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Measures the steady-state overhead of Micronaut GraphQL pipeline features on a trivial
 * {@code @NonBlocking} query: baseline execution, Automatic Persisted Queries (APQ) cache hits,
 * Micrometer metrics instrumentation, and {@code @Secured} access rule checks.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(value = 3, jvmArgsAppend = {"-Xms1g", "-Xmx1g"})
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 5, time = 2)
public class PipelineFeaturesBenchmark {

    private static final String QUERY = "{ fastPing }";
    private static final String SECURED_QUERY = "{ securedPing }";
    private static final String QUERY_HASH = sha256(QUERY);
    private static final Map<String, Object> APQ_EXTENSIONS = Map.of(
            "persistedQuery", Map.of("version", 1, "sha256Hash", QUERY_HASH)
    );
    private static final Map<String, Object> EXPECTED = Map.of("fastPing", "pong");
    private static final Map<String, Object> EXPECTED_SECURED = Map.of("securedPing", "pong");

    @Param({"baseline", "apq", "metrics", "secured"})
    String feature;

    private ApplicationContext context;
    private GraphQLExecutor executor;

    @Setup
    public void setup() {
        Map<String, Object> extra = switch (feature) {
            case "baseline" -> Map.of();
            case "apq" -> Map.of(
                    "graphql.persisted-documents.enabled", true,
                    "graphql.persisted-documents.automatic.enabled", true
            );
            case "metrics" -> Map.of("benchmark.metrics", "true");
            case "secured" -> Map.of("benchmark.secured", "true");
            default -> throw new IllegalArgumentException(feature);
        };
        context = Apps.start(Apps.SCHEMA_FIRST, extra);
        executor = context.getBean(GraphQLExecutor.class);
        if ("apq".equals(feature)) {
            // Prime APQ cache once before steady-state benchmark measurements
            Apps.check("apq-prime", Apps.ok(executor.execute(GraphQLRequest.builder(QUERY)
                    .extensions(APQ_EXTENSIONS)
                    .build()).toCompletableFuture().join()), EXPECTED);
        }
        Apps.check(feature, execute(), "secured".equals(feature) ? EXPECTED_SECURED : EXPECTED);
        if ("metrics".equals(feature)) {
            // the same answer comes without metrics: the score is only that of metrics if they are recorded
            Timer requests = context.getBean(MeterRegistry.class).find(GraphQLMetrics.REQUEST).timer();
            if (requests == null || requests.count() != 1) {
                throw new IllegalStateException("The query of the setup was not recorded by the " + GraphQLMetrics.REQUEST
                        + " timer: " + (requests == null ? "there is no timer" : requests.count() + " recorded"));
            }
        }
    }

    @TearDown
    public void tearDown() {
        context.close();
    }

    @Benchmark
    public ExecutionResult execute() {
        if ("apq".equals(feature)) {
            return Apps.ok(executor.execute(GraphQLRequest.builder("")
                    .extensions(APQ_EXTENSIONS)
                    .build()).toCompletableFuture().join());
        }
        if ("secured".equals(feature)) {
            return Apps.execute(executor, SECURED_QUERY);
        }
        return Apps.execute(executor, QUERY);
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Factory
    static class FeatureBeans {

        @Singleton
        @Requires(property = "benchmark.metrics", value = "true")
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }

        @Singleton
        @Requires(property = "benchmark.secured", value = "true")
        GraphQLRolesResolver rolesResolver() {
            List<String> roles = List.of("ROLE_BENCH");
            return (request, graphQLContext) -> roles;
        }
    }
}
