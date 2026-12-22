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
package io.micronaut.graphql.benchmarks.allocation;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * The bytes that each benchmark of a JMH run with the {@code gc} profiler allocated per operation.
 *
 * @param environment the JDK and the JMH that measured them
 * @param bytes       the bytes per operation of each benchmark, by its name and parameters, such as
 *                    {@code NPlusOneBenchmark.query[callCost=0,resolver=naive]}
 */
record AllocationResults(String environment, SortedMap<String, Long> bytes) {

    private static final String METRIC = "gc.alloc.rate.norm";

    /**
     * @param file the results of a JMH run, as JMH writes them with {@code -rf json}
     * @return the bytes each benchmark allocated
     */
    static AllocationResults read(Path file) {
        JsonNode results = JsonMapper.shared().readTree(file);
        if (!results.isArray() || results.isEmpty()) {
            throw new IllegalArgumentException(file + " has no JMH results");
        }
        SortedMap<String, Long> bytes = new TreeMap<>();
        for (JsonNode result : results) {
            String name = name(result);
            if (bytes.put(name, Math.round(median(name, result.path("secondaryMetrics").path(METRIC)))) != null) {
                throw new IllegalArgumentException(file + " has more than one result for " + name);
            }
        }
        JsonNode first = results.get(0);
        String environment = "JDK " + first.path("jdkVersion").asString() + " (" + first.path("vmName").asString() + "), JMH "
                + first.path("jmhVersion").asString();
        return new AllocationResults(environment, bytes);
    }

    private static String name(JsonNode result) {
        String[] parts = result.path("benchmark").asString().split("\\.");
        if (parts.length < 2) {
            throw new IllegalArgumentException("Not a JMH result: " + result);
        }
        SortedMap<String, String> parameters = new TreeMap<>();
        result.path("params").forEachEntry((key, value) -> parameters.put(key, value.asString()));
        String name = parts[parts.length - 2] + "." + parts[parts.length - 1];
        return parameters.isEmpty() ? name : name + parameters.toString().replace('{', '[').replace('}', ']').replace(", ", ",");
    }

    /**
     * The median of the iterations, not JMH's score, which is their mean. What other threads allocate
     * while an iteration runs, such as JMH's own when the last one of a fork ends, counts towards it, so
     * that one iteration can be far above the others. One can also be below them, so it isn't the lowest.
     */
    private static double median(String name, JsonNode metric) {
        List<Double> iterations = new ArrayList<>();
        for (JsonNode fork : metric.path("rawData")) {
            for (JsonNode iteration : fork) {
                iterations.add(iteration.asDouble());
            }
        }
        if (iterations.isEmpty() || iterations.stream().anyMatch(value -> !Double.isFinite(value) || value <= 0)) {
            throw new IllegalArgumentException(name + " has no " + METRIC + ": run JMH with -prof gc");
        }
        iterations.sort(null);
        int middle = iterations.size() / 2;
        return iterations.size() % 2 == 1 ? iterations.get(middle) : (iterations.get(middle - 1) + iterations.get(middle)) / 2;
    }
}
