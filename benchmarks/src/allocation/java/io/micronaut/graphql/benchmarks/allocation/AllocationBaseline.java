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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * The bytes per operation that each benchmark is expected to allocate: a text file with a line for
 * each benchmark, sorted, so that a change of the baseline reads well in a diff.
 *
 * @param environment the JDK and the JMH that measured them, or an empty string if the file doesn't say
 * @param bytes       the bytes per operation of each benchmark, by its name and parameters
 */
record AllocationBaseline(String environment, SortedMap<String, Long> bytes) {

    private static final String ENVIRONMENT = "# Measured with ";

    /**
     * @param file the baseline
     * @return its values
     */
    static AllocationBaseline read(Path file) throws IOException {
        String environment = "";
        SortedMap<String, Long> bytes = new TreeMap<>();
        int number = 0;
        for (String line : Files.readAllLines(file)) {
            number++;
            if (line.startsWith(ENVIRONMENT)) {
                environment = line.substring(ENVIRONMENT.length()).strip();
            }
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] columns = line.strip().split("\\s+");
            if (columns.length != 2 || !columns[0].matches("0|[1-9][0-9]*")) {
                throw new IllegalArgumentException(file + ":" + number + ": expected the bytes and the benchmark, got: " + line);
            }
            if (bytes.put(columns[1], Long.valueOf(columns[0])) != null) {
                throw new IllegalArgumentException(file + ":" + number + ": " + columns[1] + " is there twice");
            }
        }
        return new AllocationBaseline(environment, bytes);
    }

    /**
     * Writes measured values as the new baseline.
     *
     * @param file    the baseline
     * @param results the measured values
     */
    static void write(Path file, AllocationResults results) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add("# The bytes that each benchmark allocates per operation, which :benchmarks:checkAllocation compares with.");
        lines.add("# Written by ./gradlew :benchmarks:updateAllocationBaseline: see \"The allocation check\" in README.md.");
        lines.add(ENVIRONMENT + results.environment());
        int width = results.bytes().values().stream().mapToInt(value -> value.toString().length()).max().orElse(1);
        results.bytes().forEach((name, value) -> lines.add(" ".repeat(width - value.toString().length()) + value + " " + name));
        Files.write(file, lines);
    }
}
