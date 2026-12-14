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
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.BlockingHttpClient;
import io.micronaut.http.client.HttpClient;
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

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * How many trivial queries per second does a Micronaut GraphQL application serve over HTTP?
 * A {@code POST /graphql} of {@code { ping }} through the embedded Netty server, sent with the
 * Micronaut HTTP client from the benchmark thread, over loopback, with the default configuration.
 *
 * <ul>
 *     <li>{@code ping}: {@link PingGraphQLFactory}, a {@code GraphQL} bean of the application's
 *     own with one field, whose data fetcher runs on the event loop. This class and that one use
 *     no Micronaut GraphQL type, so that they also run against 5.x: see the README.</li>
 *     <li>{@code schema-first}: the annotated API, whose resolver method runs on the blocking
 *     executor, as it does by default.</li>
 *     <li>{@code schema-first-nonblocking}: the same annotated API calling {@code @NonBlocking}
 *     {@code fastPing}, without offloading to the blocking executor.</li>
 * </ul>
 *
 * <p>Noisy: the client, the server's event loop and the executor share the machine with the
 * benchmark, so the result depends on the cores and on what else runs. It shows the order of
 * magnitude, and the cost of HTTP and JSON next to the in-process benchmarks, not a server's
 * capacity. Run it with more threads ({@code -t}) to load the server concurrently.</p>
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Fork(value = 3, jvmArgsAppend = {"-Xms1g", "-Xmx1g"})
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 5, time = 2)
public class HttpEndToEndBenchmark {

    private static final String PING_BODY = "{\"query\":\"{ ping }\"}";
    private static final String PING_EXPECTED = "{\"data\":{\"ping\":\"pong\"}}";
    private static final String FAST_PING_BODY = "{\"query\":\"{ fastPing }\"}";
    private static final String FAST_PING_EXPECTED = "{\"data\":{\"fastPing\":\"pong\"}}";

    @Param({"ping", "schema-first", "schema-first-nonblocking"})
    String api;

    @Param({"application/graphql-response+json", "application/json"})
    String accept;

    private EmbeddedServer server;
    private HttpClient client;
    private BlockingHttpClient blocking;
    private String requestBody;
    private String expectedResponse;
    private MediaType acceptMediaType;

    @Setup
    public void setup() {
        Map<String, Object> configuration = new HashMap<>();
        configuration.put("micronaut.server.port", -1);
        boolean nonBlocking = "schema-first-nonblocking".equals(api);
        configuration.put("benchmark.api", nonBlocking ? "schema-first" : api);
        if (nonBlocking || "schema-first".equals(api)) {
            // both API modules index their SDL: load only this one's
            configuration.put("graphql.schema.locations", "classpath:graphql/library.graphqls");
        }
        requestBody = nonBlocking ? FAST_PING_BODY : PING_BODY;
        expectedResponse = nonBlocking ? FAST_PING_EXPECTED : PING_EXPECTED;
        acceptMediaType = MediaType.of(accept);
        server = ApplicationContext.run(EmbeddedServer.class, configuration);
        client = server.getApplicationContext().createBean(HttpClient.class, server.getURL());
        blocking = client.toBlocking();
        ping();
    }

    @TearDown
    public void tearDown() {
        client.close();
        server.getApplicationContext().close();
    }

    @Benchmark
    public String ping() {
        String body = blocking.retrieve(HttpRequest.POST("/graphql", requestBody)
                .contentType(MediaType.APPLICATION_JSON_TYPE)
                .accept(acceptMediaType), String.class);
        if (!expectedResponse.equals(body)) {
            throw new IllegalStateException("POST /graphql returned " + body + ", expected " + expectedResponse);
        }
        return body;
    }
}
