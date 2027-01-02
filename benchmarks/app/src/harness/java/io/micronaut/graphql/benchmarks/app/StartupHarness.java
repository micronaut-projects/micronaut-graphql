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

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.ToDoubleFunction;

/**
 * Measures the startup of an application process: the time from starting the process to its first
 * successful response, and its resident set size (RSS), on the JVM or as a native image.
 *
 * <p>Each run starts the command as a new process, with the port in {@code MICRONAUT_SERVER_PORT}
 * and the API in {@code BENCHMARK_API}, sends {@code POST /graphql} with the 100-item list until it
 * answers with its data, and records the time. It then reads the process's RSS, sends
 * {@code --load} more requests, reads the RSS again, and stops the process. The RSS comes from
 * {@code /proc/<pid>/status} on Linux and from {@code ps -o rss=} elsewhere, such as on macOS.</p>
 *
 * <pre>
 * StartupHarness [--runs 20] [--discard 1] [--load 1000] [--api schema-first] [--label name]
 *                [--out results.json] -- command [args...]
 * </pre>
 */
public final class StartupHarness {

    private static final String QUERY = "{\"query\":\"{ books(first: 100) { id title pages isbn year price rating language available publisher } }\"}";
    private static final Duration START_TIMEOUT = Duration.ofSeconds(120);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);
    private static final int BOOKS = 100;

    private StartupHarness() {
    }

    /**
     * One run.
     *
     * @param ttfrMs      the time to the first response, in milliseconds
     * @param rssKb       the RSS after the first response, in KB
     * @param rssLoadedKb the RSS after the load, in KB
     */
    record Run(double ttfrMs, long rssKb, long rssLoadedKb) {
    }

    /**
     * @param args the arguments
     * @throws Exception if a run fails
     */
    public static void main(String[] args) throws Exception {
        int runs = 20;
        int discard = 1;
        int load = 1000;
        String api = "schema-first";
        String label = "";
        Path out = null;
        List<String> command = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--runs" -> runs = Integer.parseInt(args[++i]);
                case "--discard" -> discard = Integer.parseInt(args[++i]);
                case "--load" -> load = Integer.parseInt(args[++i]);
                case "--api" -> api = args[++i];
                case "--label" -> label = args[++i];
                case "--out" -> out = Path.of(args[++i]);
                case "--" -> {
                    command.addAll(Arrays.asList(args).subList(i + 1, args.length));
                    i = args.length;
                }
                default -> throw new IllegalArgumentException("Unknown argument " + args[i]);
            }
        }
        if (command.isEmpty()) {
            throw new IllegalArgumentException("No command: StartupHarness [options] -- command [args...]");
        }
        // before the first process: a recording without measurements is no recording
        if (runs < 1) {
            throw new IllegalArgumentException("--runs must be at least 1, not " + runs);
        }
        if (discard < 0) {
            throw new IllegalArgumentException("--discard cannot be negative, not " + discard);
        }
        if (load < 0) {
            throw new IllegalArgumentException("--load cannot be negative, not " + load);
        }
        List<Run> results = new ArrayList<>();
        for (int i = 0; i < discard + runs; i++) {
            Run run = run(command, api, load);
            boolean discarded = i < discard;
            System.out.printf(Locale.ROOT, "%s %d: first response %.1f ms, RSS %d KB, after %d requests %d KB%n",
                    discarded ? "discarded" : "run", discarded ? i + 1 : i - discard + 1, run.ttfrMs(), run.rssKb(), load, run.rssLoadedKb());
            if (!discarded) {
                results.add(run);
            }
        }
        String json = json(label, api, command, load, results);
        if (out != null) {
            Files.createDirectories(out.toAbsolutePath().getParent());
            Files.writeString(out, json);
            System.out.println("Wrote " + out);
        } else {
            System.out.println(json);
        }
    }

    private static Run run(List<String> command, String api, int load) throws Exception {
        int port = freePort();
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.environment().put("MICRONAUT_SERVER_PORT", Integer.toString(port));
        builder.environment().put("BENCHMARK_API", api);
        builder.redirectErrorStream(true);
        Path log = Files.createTempFile("startup-harness", ".log");
        builder.redirectOutput(log.toFile());
        HttpClient client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(1))
                .build();
        URI uri = URI.create("http://localhost:" + port + "/graphql");
        HttpRequest request = request(uri, REQUEST_TIMEOUT);
        long start = System.nanoTime();
        Process process = builder.start();
        long arrived = 0;
        try {
            Instant deadline = Instant.now().plus(START_TIMEOUT);
            while (true) {
                if (!process.isAlive()) {
                    throw new IllegalStateException("The application exited with " + process.exitValue() + ":\n" + Files.readString(log));
                }
                Duration remaining = Duration.between(Instant.now(), deadline);
                if (remaining.isNegative() || remaining.isZero()) {
                    throw new IllegalStateException("No response within " + START_TIMEOUT + ":\n" + Files.readString(log));
                }
                // bounded by the deadline, since an application that accepts the connection may not answer
                HttpResponse<String> response = send(client, request(uri, remaining), remaining);
                if (response != null && response.statusCode() == 200) {
                    arrived = System.nanoTime();
                    check(response.body());
                    break;
                }
                Thread.sleep(1);
            }
            double ttfrMs = (arrived - start) / 1_000_000.0;
            long rss = rssKb(process.pid());
            for (int i = 0; i < load; i++) {
                HttpResponse<String> response = send(client, request, REQUEST_TIMEOUT);
                if (response == null) {
                    throw new IllegalStateException("No complete response within " + REQUEST_TIMEOUT + ":\n" + Files.readString(log));
                }
                check(response.body());
            }
            return new Run(ttfrMs, rss, rssKb(process.pid()));
        } finally {
            client.close();
            process.destroy();
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                process.destroyForcibly().waitFor();
            }
            Files.deleteIfExists(log);
        }
    }

    /**
     * Sends a request and waits for its whole response, body included, at most the given time: the
     * timeout of a request bounds the wait for its headers only, on JDK 25, so an application that
     * sends them but not all of the body would otherwise hold the harness past its deadlines. The
     * exchange is cancelled when the time is up, so that the application can then be stopped.
     *
     * @return the response, or {@code null} if it did not arrive in time or the connection failed,
     * such as when the application is not listening yet
     */
    private static HttpResponse<String> send(HttpClient client, HttpRequest request, Duration timeout)
            throws InterruptedException {
        CompletableFuture<HttpResponse<String>> exchange = client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        try {
            return exchange.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            exchange.cancel(true);
            return null;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException) {
                return null;
            }
            throw new IllegalStateException("The request failed", e.getCause());
        } catch (InterruptedException e) {
            exchange.cancel(true);
            throw e;
        }
    }

    private static HttpRequest request(URI uri, Duration timeout) {
        return HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(QUERY))
                .build();
    }

    /**
     * Checks that a response has the books of the fixture: books {@code b0} to {@code b99}, which
     * both APIs of the application compute from their numbers.
     *
     * @param body the body of a response
     */
    static void check(String body) {
        if (!body.startsWith("{\"data\":{\"books\":[") || body.contains("\"errors\"")) {
            throw new IllegalStateException("Unexpected response: " + body);
        }
        int books = 0;
        for (int i = body.indexOf("\"id\":"); i >= 0; i = body.indexOf("\"id\":", i + 1)) {
            books++;
        }
        if (books != BOOKS) {
            throw new IllegalStateException("Expected " + BOOKS + " books, got " + books + ": " + body);
        }
        for (int number = 0; number < BOOKS; number++) {
            if (!body.contains("{\"id\":\"b" + number + "\",\"title\":\"Book " + number + "\",")) {
                throw new IllegalStateException("Book b" + number + " is missing: " + body);
            }
        }
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    /**
     * @param pid a process
     * @return its resident set size, in KB
     */
    static long rssKb(long pid) throws IOException, InterruptedException {
        Path status = Path.of("/proc/" + pid + "/status");
        if (Files.isReadable(status)) {
            for (String line : Files.readAllLines(status)) {
                if (line.startsWith("VmRSS:")) {
                    return Long.parseLong(line.substring("VmRSS:".length()).replace("kB", "").trim());
                }
            }
        }
        Process ps = new ProcessBuilder("ps", "-o", "rss=", "-p", Long.toString(pid)).redirectErrorStream(true).start();
        String output = new String(ps.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        if (ps.waitFor() != 0 || output.isEmpty()) {
            throw new IllegalStateException("ps found no RSS for process " + pid + ": " + output);
        }
        return Long.parseLong(output);
    }

    private static String json(String label, String api, List<String> command, int load, List<Run> runs) {
        StringBuilder json = new StringBuilder("{\n");
        json.append("  \"label\": ").append(quote(label)).append(",\n");
        json.append("  \"api\": ").append(quote(api)).append(",\n");
        json.append("  \"command\": [");
        for (int i = 0; i < command.size(); i++) {
            json.append(i == 0 ? "" : ", ").append(quote(command.get(i)));
        }
        json.append("],\n");
        json.append("  \"os\": ").append(quote(System.getProperty("os.name") + " " + System.getProperty("os.version") + " " + System.getProperty("os.arch"))).append(",\n");
        json.append("  \"processors\": ").append(Runtime.getRuntime().availableProcessors()).append(",\n");
        json.append("  \"load\": ").append(load).append(",\n");
        json.append("  \"summary\": {\n");
        json.append("    \"timeToFirstResponseMs\": ").append(stats(runs, Run::ttfrMs)).append(",\n");
        json.append("    \"rssKb\": ").append(stats(runs, Run::rssKb)).append(",\n");
        json.append("    \"rssAfterLoadKb\": ").append(stats(runs, Run::rssLoadedKb)).append("\n");
        json.append("  },\n");
        json.append("  \"runs\": [\n");
        for (int i = 0; i < runs.size(); i++) {
            Run run = runs.get(i);
            json.append(String.format(Locale.ROOT, "    {\"timeToFirstResponseMs\": %.3f, \"rssKb\": %d, \"rssAfterLoadKb\": %d}%s%n",
                    run.ttfrMs(), run.rssKb(), run.rssLoadedKb(), i + 1 < runs.size() ? "," : ""));
        }
        return json.append("  ]\n}\n").toString();
    }

    private static String stats(List<Run> runs, ToDoubleFunction<Run> value) {
        double[] values = runs.stream().mapToDouble(value).sorted().toArray();
        if (values.length == 0) {
            return "null";
        }
        return String.format(Locale.ROOT, "{\"min\": %.3f, \"median\": %.3f, \"p90\": %.3f, \"max\": %.3f, \"mean\": %.3f}",
                values[0], percentile(values, 0.5), percentile(values, 0.9), values[values.length - 1], Arrays.stream(values).average().orElse(0));
    }

    private static double percentile(double[] sorted, double p) {
        int index = (int) Math.ceil(p * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, index))];
    }

    private static String quote(String value) {
        StringBuilder quoted = new StringBuilder("\"");
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> quoted.append("\\\"");
                case '\\' -> quoted.append("\\\\");
                case '\n' -> quoted.append("\\n");
                default -> quoted.append(c < 0x20 ? String.format("\\u%04x", (int) c) : String.valueOf(c));
            }
        }
        return quoted.append('"').toString();
    }
}
