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
import java.util.Locale;
import java.util.TreeSet;

/**
 * Compares what the benchmarks allocate per operation with the committed baseline, so that a change
 * that makes a request allocate more fails the build. The tasks {@code checkAllocation} and
 * {@code updateAllocationBaseline} of {@code benchmarks/build.gradle} run it.
 *
 * @param failures     what fails the check: a benchmark that allocates more than the tolerance above its
 *                     baseline, that has no baseline, or that has one but was not measured
 * @param improvements the benchmarks that allocate less than the tolerance below their baseline, which
 *                     should be lowered so that it keeps what was gained, but doesn't fail the check
 */
record AllocationCheck(List<String> failures, List<String> improvements) {

    /**
     * Runs the comparison, or writes the measured values as the new baseline.
     *
     * @param args {@code check <results> <baseline> <tolerance, in percent> <report>}, or
     *             {@code update <results> <baseline>}
     */
    public static void main(String[] args) throws IOException {
        if (args.length == 3 && "update".equals(args[0])) {
            AllocationBaseline.write(Path.of(args[2]), AllocationResults.read(Path.of(args[1])));
            System.out.println("Wrote " + args[2] + ": commit it, and say in the commit why the allocation changed");
            return;
        }
        if (args.length != 5 || !"check".equals(args[0])) {
            throw new IllegalArgumentException("Expected: check <results> <baseline> <tolerance> <report>, or update <results> <baseline>");
        }
        AllocationResults results = AllocationResults.read(Path.of(args[1]));
        AllocationBaseline baseline = AllocationBaseline.read(Path.of(args[2]));
        double tolerance = Double.parseDouble(args[3]);
        AllocationCheck check = compare(baseline, results, tolerance);
        String report = check.report(baseline, results, tolerance);
        Files.writeString(Path.of(args[4]), report);
        if (check.failures().isEmpty()) {
            System.out.print(report);
        } else {
            System.err.print(report);
            System.exit(1);
        }
    }

    /**
     * @param baseline  the baseline
     * @param results   the measured values
     * @param tolerance how far, in percent of its baseline, a benchmark may be from it
     * @return the outcome
     */
    static AllocationCheck compare(AllocationBaseline baseline, AllocationResults results, double tolerance) {
        List<String> failures = new ArrayList<>();
        List<String> improvements = new ArrayList<>();
        TreeSet<String> names = new TreeSet<>(baseline.bytes().keySet());
        names.addAll(results.bytes().keySet());
        for (String name : names) {
            Long expected = baseline.bytes().get(name);
            Long measured = results.bytes().get(name);
            if (expected == null) {
                failures.add(String.format(Locale.ROOT, "%s is not in the baseline: it allocates %,d B/op", name, measured));
            } else if (measured == null) {
                failures.add(String.format(Locale.ROOT, "%s is in the baseline, with %,d B/op, but was not measured", name, expected));
            } else {
                double difference = difference(expected, measured);
                String line = String.format(Locale.ROOT, "%s: baseline %,d B/op, measured %,d B/op, difference %+,d B/op",
                        name, expected, measured, measured - expected);
                if (expected != 0) {
                    line += String.format(Locale.ROOT, " (%+.2f%%)", difference);
                }
                if (difference > tolerance) {
                    failures.add(line);
                } else if (difference < -tolerance) {
                    improvements.add(line);
                }
            }
        }
        return new AllocationCheck(failures, improvements);
    }

    /**
     * @return the difference in percent of the baseline, which no tolerance allows for a benchmark
     * that is expected to allocate nothing, and allocates a byte or more
     */
    private static double difference(long expected, long measured) {
        if (expected == 0) {
            return measured == 0 ? 0 : Double.POSITIVE_INFINITY;
        }
        return 100.0 * (measured - expected) / expected;
    }

    /**
     * @return the outcome as text
     */
    String report(AllocationBaseline baseline, AllocationResults results, double tolerance) {
        StringBuilder report = new StringBuilder();
        if (failures.isEmpty()) {
            report.append(String.format(Locale.ROOT, "The allocation check passed: none of %d benchmarks allocates more than %s%% above its baseline.%n",
                    results.bytes().size(), tolerance));
        } else {
            report.append(String.format(Locale.ROOT, "The allocation check failed (tolerance %s%%):%n", tolerance));
            failures.forEach(line -> report.append("  ").append(line).append(System.lineSeparator()));
            report.append(String.format("Baseline measured with %s%nThis run measured with  %s%n",
                    baseline.environment().isEmpty() ? "an unknown JDK" : baseline.environment(), results.environment()));
            report.append(String.format("If the change is intended, run ./gradlew :benchmarks:updateAllocationBaseline and commit the baseline: "
                    + "see \"The allocation check\" in benchmarks/README.md.%n"));
        }
        if (!improvements.isEmpty()) {
            report.append(String.format("These allocate less than their baseline: update it, so that the check keeps the improvement.%n"));
            improvements.forEach(line -> report.append("  ").append(line).append(System.lineSeparator()));
        }
        return report.toString();
    }
}
