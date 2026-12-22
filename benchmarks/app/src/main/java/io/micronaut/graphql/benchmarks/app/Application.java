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
package io.micronaut.graphql.benchmarks.app;

import io.micronaut.runtime.Micronaut;

import java.util.HashMap;
import java.util.Map;

/**
 * The application of the startup harness: one of the benchmark APIs over HTTP, with the default
 * configuration. The API is the {@code benchmark.api} system property, or the {@code BENCHMARK_API}
 * environment variable: {@code schema-first} (the default), {@code code-first} or
 * {@code hand-written}.
 */
public final class Application {

    private static final String API_PROPERTY = "benchmark.api";

    private Application() {
    }

    /**
     * @param args the arguments
     */
    public static void main(String[] args) {
        String api = System.getProperty(API_PROPERTY, System.getenv().getOrDefault("BENCHMARK_API", "schema-first"));
        Map<String, Object> properties = new HashMap<>();
        properties.put(API_PROPERTY, api);
        // both API modules are on the classpath, and the runtime would merge their schemas: the
        // application parses only this one's SDL, which a native image, whose services are found at
        // build time, could not otherwise choose
        switch (api) {
            case "schema-first" -> properties.put("graphql.schema.locations", "classpath:graphql/library.graphqls");
            case "code-first" -> properties.put("graphql.schema.locations", "classpath:META-INF/micronaut/graphql/generated/codefirst/schema.graphqls");
            case "hand-written" -> { }
            default -> throw new IllegalArgumentException("Unknown API " + api);
        }
        Micronaut.build(args).mainClass(Application.class).properties(properties).start();
    }
}
