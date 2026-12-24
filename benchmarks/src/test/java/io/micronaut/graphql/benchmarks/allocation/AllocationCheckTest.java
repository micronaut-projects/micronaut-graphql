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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AllocationCheckTest {

    @TempDir
    Path directory;

    @Test
    void acceptsAllocationUpToTheTolerance() {
        AllocationCheck check = compare(Map.of("A.a", 1000L, "A.b", 1000L, "A.c", 1000L), Map.of("A.a", 1000L, "A.b", 1010L, "A.c", 990L));

        assertEquals(List.of(), check.failures());
        assertEquals(List.of(), check.improvements());
    }

    @Test
    void failsABenchmarkThatAllocatesMoreThanTheTolerance() {
        AllocationCheck check = compare(Map.of("A.a", 1000L, "A.b", 20000L), Map.of("A.a", 1000L, "A.b", 20201L));

        assertEquals(List.of("A.b: baseline 20,000 B/op, measured 20,201 B/op, difference +201 B/op (+1.01%)"), check.failures());
    }

    @Test
    void failsABenchmarkThatAllocatedNothingAndNowDoes() {
        AllocationCheck check = compare(Map.of("A.a", 0L, "A.b", 0L), Map.of("A.a", 0L, "A.b", 16L));

        assertEquals(List.of("A.b: baseline 0 B/op, measured 16 B/op, difference +16 B/op"), check.failures());
        assertEquals(List.of(), check.improvements());
    }

    @Test
    void failsABenchmarkWithoutABaseline() {
        AllocationCheck check = compare(Map.of("A.a", 1000L), Map.of("A.a", 1000L, "A.added", 1234L));

        assertEquals(List.of("A.added is not in the baseline: it allocates 1,234 B/op"), check.failures());
    }

    @Test
    void failsABaselineThatWasNotMeasured() {
        AllocationCheck check = compare(Map.of("A.a", 1000L, "A.removed", 1234L), Map.of("A.a", 1000L));

        assertEquals(List.of("A.removed is in the baseline, with 1,234 B/op, but was not measured"), check.failures());
    }

    @Test
    void reportsAnImprovementWithoutFailing() {
        AllocationCheck check = compare(Map.of("A.a", 1000L), Map.of("A.a", 500L));

        assertEquals(List.of(), check.failures());
        assertEquals(List.of("A.a: baseline 1,000 B/op, measured 500 B/op, difference -500 B/op (-50.00%)"), check.improvements());
        String report = check.report(baseline(Map.of("A.a", 1000L)), results(Map.of("A.a", 500L)), 1);
        assertTrue(report.contains("The allocation check passed"), report);
        assertTrue(report.contains(check.improvements().get(0)), report);
    }

    @Test
    void reportsEachFailureAndHowToUpdateTheBaseline() {
        AllocationBaseline baseline = baseline(Map.of("A.a", 1000L));
        AllocationResults results = results(Map.of("A.a", 1500L, "A.added", 10L));

        AllocationCheck check = AllocationCheck.compare(baseline, results, 1);
        String report = check.report(baseline, results, 1);

        assertEquals(2, check.failures().size());
        check.failures().forEach(failure -> assertTrue(report.contains(failure), report));
        assertTrue(report.contains("The allocation check failed (tolerance 1.0%)"), report);
        assertTrue(report.contains("Baseline measured with JDK 1"), report);
        assertTrue(report.contains("This run measured with  JDK 2"), report);
        assertTrue(report.contains(":benchmarks:updateAllocationBaseline"), report);
    }

    @Test
    void readsTheMedianOfTheIterationsOfAJmhResult() throws IOException {
        AllocationResults results = AllocationResults.read(jmh("""
                [
                  {"jmhVersion": "1.37", "benchmark": "io.micronaut.B.query", "jdkVersion": "25.0.4", "vmName": "OpenJDK 64-Bit Server VM",
                   "params": {"resolver": "naive", "callCost": "0"},
                   "secondaryMetrics": {"gc.alloc.rate.norm": {"score": 5000.0, "rawData": [[1000.2, 13000.0, 1000.4, 900.0, 1000.3]]}}},
                  {"jmhVersion": "1.37", "benchmark": "io.micronaut.B.plain",
                   "secondaryMetrics": {"gc.alloc.rate.norm": {"score": 25.0, "rawData": [[10.0, 20.0], [30.0, 40.0]]}}}
                ]
                """));

        assertEquals(Map.of("B.query[callCost=0,resolver=naive]", 1000L, "B.plain", 25L), results.bytes());
        assertEquals("JDK 25.0.4 (OpenJDK 64-Bit Server VM), JMH 1.37", results.environment());
    }

    @Test
    void rejectsResultsWithoutTheGcProfiler() throws IOException {
        Path file = jmh("""
                [{"benchmark": "io.micronaut.B.query", "secondaryMetrics": {}}]
                """);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> AllocationResults.read(file));
        assertEquals("B.query has no gc.alloc.rate.norm: run JMH with -prof gc", e.getMessage());
    }

    @Test
    void rejectsARunThatMeasuredNothing() throws IOException {
        Path file = jmh("[]");

        assertThrows(IllegalArgumentException.class, () -> AllocationResults.read(file));
    }

    @Test
    void readsTheBaselineItWrites() throws IOException {
        Path file = directory.resolve("baseline.txt");
        AllocationResults results = results(Map.of("A.a[x=1,y=2]", 12345L, "A.b", 7L));

        AllocationBaseline.write(file, results);

        assertEquals(new AllocationBaseline(results.environment(), results.bytes()), AllocationBaseline.read(file));
        assertEquals(List.of("12345 A.a[x=1,y=2]", "    7 A.b"),
                Files.readAllLines(file).stream().filter(line -> !line.startsWith("#")).toList());
    }

    @Test
    void acceptsABaselineOfLessThanAByteThatItWrote() throws IOException {
        Path results = jmh("""
                [
                  {"benchmark": "io.micronaut.B.fraction", "secondaryMetrics": {"gc.alloc.rate.norm": {"rawData": [[0.25, 0.2, 0.3]]}}},
                  {"benchmark": "io.micronaut.B.nothing", "secondaryMetrics": {"gc.alloc.rate.norm": {"rawData": [[0.0]]}}}
                ]
                """);
        Path baseline = directory.resolve("baseline.txt");
        Path report = directory.resolve("report.txt");

        AllocationCheck.main(new String[] {"update", results.toString(), baseline.toString()});
        AllocationCheck.main(new String[] {"check", results.toString(), baseline.toString(), "2", report.toString()});

        assertEquals(Map.of("B.fraction", 0L, "B.nothing", 0L), AllocationBaseline.read(baseline).bytes());
        assertTrue(Files.readString(report).startsWith("The allocation check passed"));
    }

    @Test
    void namesTheLineOfTheBaselineThatIsWrong() throws IOException {
        Path file = directory.resolve("baseline.txt");
        Files.writeString(file, "# a comment\n1000 A.a\nA.b 1000\n");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> AllocationBaseline.read(file)).getMessage().contains("baseline.txt:3"));

        Files.writeString(file, "1000 A.a\n2000 A.a\n");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> AllocationBaseline.read(file)).getMessage().contains("baseline.txt:2"));
    }

    private Path jmh(String json) throws IOException {
        return Files.writeString(directory.resolve("results.json"), json);
    }

    private static AllocationCheck compare(Map<String, Long> baseline, Map<String, Long> measured) {
        return AllocationCheck.compare(baseline(baseline), results(measured), 1);
    }

    private static AllocationBaseline baseline(Map<String, Long> bytes) {
        return new AllocationBaseline("JDK 1", new TreeMap<>(bytes));
    }

    private static AllocationResults results(Map<String, Long> bytes) {
        return new AllocationResults("JDK 2", new TreeMap<>(bytes));
    }
}
