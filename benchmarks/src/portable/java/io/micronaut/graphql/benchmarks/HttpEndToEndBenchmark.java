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

import io.micronaut.context.ApplicationContext;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.BlockingHttpClient;
import io.micronaut.http.client.HttpClient;
import io.micronaut.json.JsonMapper;
import io.micronaut.runtime.server.EmbeddedServer;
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

import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * What does an application serve over HTTP, in throughput and in latency? A {@code POST /graphql}
 * through the embedded Netty server, sent with the Micronaut HTTP client from the benchmark thread,
 * over loopback. {@code throughput} reports operations per second; {@code latency} times a sample
 * of the requests (JMH's {@code SampleTime} mode, which skips some), so that JMH reports the
 * percentiles of the sampled latencies: p50, p90, p99, p99.9, p99.99 and p100, the slowest sampled
 * request, as a slower one may not be sampled.
 *
 * <p>The queries ({@code query}) are the cases of the in-process benchmarks:</p>
 * <ul>
 *     <li>{@code trivial}: {@code { ping }}.</li>
 *     <li>{@code list}: the 100-item list, 100 books with 10 scalars each.</li>
 *     <li>{@code batched}: N+1 with {@code @Batched}, 100 authors with their books, loaded in one
 *     backend call.</li>
 *     <li>{@code naive}: N+1 without batching, the same authors and books, loaded in one backend call
 *     for each author.</li>
 *     <li>{@code large}: the 5 KB document.</li>
 * </ul>
 *
 * <p>The applications ({@code api}):</p>
 * <ul>
 *     <li>{@code schema-first}: the annotated API with the default configuration, which runs the
 *     blocking resolver methods on the blocking executor.</li>
 *     <li>{@code schema-first-inline}: the same with {@code graphql.schema.offload-blocking: false},
 *     so that the resolver methods run on the event loop.</li>
 *     <li>{@code graphql-bean}: {@link PortableGraphQLFactory}, a {@code GraphQL} bean of the
 *     application's own, wired with {@code DataFetcher}s and data loaders. This class, that one
 *     and {@link Queries} use no Micronaut GraphQL type, so that {@code benchmarks/v5} runs the
 *     same case on Micronaut GraphQL 5.x: see the README.</li>
 * </ul>
 *
 * <p>{@code @Setup} checks the data of the first response against {@link Queries}, and keeps that
 * response: each request then fails unless its body is the same.</p>
 *
 * <p>Noisy: the client, the server's event loop and the executor share the machine with the
 * benchmark, so the result depends on the cores and on what else runs. It shows the order of
 * magnitude, and the cost of HTTP and JSON next to the in-process benchmarks, not a server's
 * capacity. Run it with more threads ({@code -t}) to load the server concurrently.</p>
 */
@State(Scope.Benchmark)
@Fork(value = 3, jvmArgsAppend = {"-Xms1g", "-Xmx1g"})
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 5, time = 2)
public class HttpEndToEndBenchmark {

    private static final String SCHEMA_FIRST = "schema-first";
    private static final String SCHEMA_FIRST_INLINE = "schema-first-inline";

    @Param({SCHEMA_FIRST, SCHEMA_FIRST_INLINE, PortableGraphQLFactory.API})
    String api;

    @Param({"trivial", "list", "batched", "naive", "large"})
    String query;

    /**
     * The {@code Accept} header. {@code application/json} is the other value; 5.x answers both
     * with {@code application/json}.
     */
    @Param({"application/graphql-response+json"})
    String accept;

    private EmbeddedServer server;
    private HttpClient client;
    private BlockingHttpClient blocking;
    private String requestBody;
    private String expectedResponse;
    private MediaType acceptMediaType;

    @Setup
    public void setup() throws IOException {
        Map<String, Object> configuration = new HashMap<>();
        configuration.put("micronaut.server.port", -1);
        switch (api) {
            case SCHEMA_FIRST, SCHEMA_FIRST_INLINE -> {
                configuration.put(PortableGraphQLFactory.API_PROPERTY, SCHEMA_FIRST);
                // both API modules index their SDL: load only this one's
                configuration.put("graphql.schema.locations", "classpath:graphql/library.graphqls");
                if (SCHEMA_FIRST_INLINE.equals(api)) {
                    configuration.put("graphql.schema.offload-blocking", false);
                }
            }
            case PortableGraphQLFactory.API -> configuration.put(PortableGraphQLFactory.API_PROPERTY, api);
            default -> throw new IllegalArgumentException("Unknown API " + api);
        }
        String document;
        Map<String, Object> expected;
        switch (query) {
            case "trivial" -> {
                document = Queries.TRIVIAL;
                expected = Queries.trivialData();
            }
            case "list" -> {
                document = Queries.LIST;
                expected = Queries.listData();
            }
            case "batched" -> {
                document = Queries.authorsWithBooks("books");
                expected = Queries.authorsWithBooksData("books");
            }
            case "naive" -> {
                document = Queries.authorsWithBooks("booksNaive");
                expected = Queries.authorsWithBooksData("booksNaive");
            }
            case "large" -> {
                document = Queries.LARGE;
                expected = Queries.largeData();
            }
            default -> throw new IllegalArgumentException("Unknown query " + query);
        }
        acceptMediaType = MediaType.of(accept);
        server = ApplicationContext.run(EmbeddedServer.class, configuration);
        JsonMapper json = server.getApplicationContext().getBean(JsonMapper.class);
        requestBody = json.writeValueAsString(Map.of("query", document));
        client = server.getApplicationContext().createBean(HttpClient.class, server.getURL());
        blocking = client.toBlocking();
        String body = send();
        Map<String, Object> response = json.readValue(body, Argument.mapOf(String.class, Object.class));
        if (response.containsKey("errors") || !normalize(response.get("data")).equals(normalize(expected))) {
            throw new IllegalStateException("POST /graphql of " + query + " returned " + body + ", expected the data " + expected);
        }
        expectedResponse = body;
    }

    @TearDown
    public void tearDown() {
        client.close();
        server.getApplicationContext().close();
    }

    /**
     * @return the response
     */
    @Benchmark
    @BenchmarkMode(Mode.Throughput)
    @OutputTimeUnit(TimeUnit.SECONDS)
    public String throughput() {
        return post();
    }

    /**
     * @return the response
     */
    @Benchmark
    @BenchmarkMode(Mode.SampleTime)
    @OutputTimeUnit(TimeUnit.MICROSECONDS)
    public String latency() {
        return post();
    }

    private String post() {
        String body = send();
        if (!expectedResponse.equals(body)) {
            throw new IllegalStateException("POST /graphql returned " + body + ", expected " + expectedResponse);
        }
        return body;
    }

    private String send() {
        return blocking.retrieve(HttpRequest.POST("/graphql", requestBody)
                .contentType(MediaType.APPLICATION_JSON_TYPE)
                .accept(acceptMediaType), String.class);
    }

    /**
     * @param value a value of a JSON document
     * @return the value with numbers as {@link BigDecimal}s, so that a parsed {@code Long} or
     * {@code Double} equals the {@code Integer} or {@code Double} of the expected data
     */
    private static Object normalize(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> normalized = new LinkedHashMap<>();
            map.forEach((k, v) -> normalized.put(k, normalize(v)));
            return normalized;
        }
        if (value instanceof List<?> list) {
            List<Object> normalized = new ArrayList<>(list.size());
            list.forEach(v -> normalized.add(normalize(v)));
            return normalized;
        }
        if (value instanceof Number number) {
            return new BigDecimal(number.toString()).stripTrailingZeros();
        }
        return value;
    }
}
