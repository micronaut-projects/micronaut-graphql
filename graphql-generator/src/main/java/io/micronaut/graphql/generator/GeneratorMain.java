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
package io.micronaut.graphql.generator;

import io.micronaut.graphql.generator.client.ClientGenerator;
import io.micronaut.graphql.generator.client.ClientGeneratorConfig;
import io.micronaut.graphql.generator.client.NullabilityMode;
import io.micronaut.graphql.generator.diff.SchemaBaseline;
import io.micronaut.graphql.generator.diff.SchemaDiffReport;
import io.micronaut.graphql.generator.diff.SchemaDiffer;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The command line entry point of the generator, used by the Gradle and Maven plugins through the same
 * classes and usable on its own:
 *
 * <pre>
 * validate        --schema &lt;path&gt;... [--operations &lt;path&gt;...] [--base-dir &lt;dir&gt;]
 * diff            --schema &lt;path&gt;... --baseline &lt;file&gt; [--report-dir &lt;dir&gt;] [--allow-breaking] [--write-baseline]
 * update-baseline --schema &lt;path&gt;... --baseline &lt;file&gt;
 * generate-client --schema &lt;path&gt;... --operations &lt;path&gt;... --output-dir &lt;dir&gt; [--package &lt;name&gt;]
 *                 [--serdeable] [--scalar &lt;Scalar|Type.field&gt;=&lt;Java type&gt;...]
 *                 [--nullability &lt;JSPECIFY|NONE&gt;] [--fail-on-unmapped-scalars] [--style &lt;name&gt;]
 * </pre>
 *
 * <p>Each {@code --schema} and {@code --operations} option takes a file or a directory to scan, and can be
 * repeated. The exit code is 0 on success, 1 when the sources have problems or the schema has breaking
 * changes, and 2 on usage errors.</p>
 *
 * @since 6.0.0
 */
public final class GeneratorMain {

    /**
     * The exit code on success.
     */
    public static final int OK = 0;

    /**
     * The exit code when the sources have problems or the schema has breaking changes.
     */
    public static final int FAILURE = 1;

    /**
     * The exit code on usage errors.
     */
    public static final int USAGE = 2;

    /**
     * The name of the text report written by {@code diff}.
     */
    public static final String DIFF_TEXT_REPORT = "schema-diff.txt";

    /**
     * The name of the JSON report written by {@code diff}.
     */
    public static final String DIFF_JSON_REPORT = "schema-diff.json";

    private static final String USAGE_TEXT = """
        Usage: GeneratorMain <command> [options]
        Commands:
          validate        --schema <path>... [--operations <path>...] [--base-dir <dir>]
          diff            --schema <path>... --baseline <file> [--report-dir <dir>] [--allow-breaking] [--write-baseline]
          update-baseline --schema <path>... --baseline <file>
          generate-client --schema <path>... --operations <path>... --output-dir <dir> [--package <name>]
                          [--serdeable] [--scalar <Scalar|Type.field>=<Java type>...]
                          [--nullability <JSPECIFY|NONE>] [--fail-on-unmapped-scalars] [--style <name>]
        """;

    private GeneratorMain() {
    }

    /**
     * Runs a command and exits with its exit code.
     *
     * @param args the command and its options
     */
    public static void main(String[] args) {
        int code = run(args, System.out, System.err);
        if (code != OK) {
            System.exit(code);
        }
    }

    /**
     * Runs a command.
     *
     * @param args the command and its options
     * @param out  the stream for reports
     * @param err  the stream for problems
     * @return the exit code
     */
    public static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length == 0) {
            err.print(USAGE_TEXT);
            return USAGE;
        }
        Options options;
        try {
            options = Options.parse(args);
        } catch (IllegalArgumentException e) {
            err.println(e.getMessage());
            err.print(USAGE_TEXT);
            return USAGE;
        }
        try {
            return switch (args[0]) {
                case "validate" -> validate(options, out, err);
                case "diff" -> diff(options, out, err);
                case "update-baseline" -> updateBaseline(options, out);
                case "generate-client" -> generateClient(options, out, err);
                default -> {
                    err.println("Unknown command: " + args[0]);
                    err.print(USAGE_TEXT);
                    yield USAGE;
                }
            };
        } catch (IllegalArgumentException e) {
            err.println(e.getMessage());
            return USAGE;
        } catch (GraphQLSourceException e) {
            err.println(e.getMessage());
            return FAILURE;
        }
    }

    private static int validate(Options options, PrintStream out, PrintStream err) {
        GraphQLValidator.Result result = GraphQLValidator.validate(options.required("--schema"), options.paths("--operations"), options.baseDir());
        if (result.isValid()) {
            out.print(result.toReport());
            return OK;
        }
        err.print(result.toReport());
        return FAILURE;
    }

    private static int diff(Options options, PrintStream out, PrintStream err) {
        Path baseline = options.requiredSingle("--baseline");
        List<Path> schema = options.required("--schema");
        if (!Files.isRegularFile(baseline)) {
            if (options.flag("--write-baseline")) {
                SchemaBaseline.write(SchemaLoader.loadOrFail(schema, options.baseDir()), baseline);
                out.println("Wrote the schema baseline " + baseline);
                return OK;
            }
            err.println("The schema baseline " + baseline + " does not exist. Run update-baseline to create it.");
            return FAILURE;
        }
        SchemaDiffReport report = SchemaDiffer.diff(baseline, schema, options.baseDir());
        Path reportDir = options.single("--report-dir");
        if (reportDir != null) {
            writeReports(report, reportDir);
        }
        boolean failed = report.hasBreakingChanges() && !options.flag("--allow-breaking");
        (failed ? err : out).print(report.toText());
        if (options.flag("--write-baseline")) {
            SchemaBaseline.write(SchemaLoader.loadOrFail(schema, options.baseDir()), baseline);
            out.println("Wrote the schema baseline " + baseline);
            return OK;
        }
        return failed ? FAILURE : OK;
    }

    /**
     * Writes the text and JSON reports of a diff.
     *
     * @param report    the report
     * @param reportDir the directory of the reports
     */
    public static void writeReports(SchemaDiffReport report, Path reportDir) {
        try {
            Files.createDirectories(reportDir);
            Files.writeString(reportDir.resolve(DIFF_TEXT_REPORT), report.toText());
            Files.writeString(reportDir.resolve(DIFF_JSON_REPORT), report.toJson());
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to write the schema diff reports to " + reportDir + ": " + e.getMessage(), e);
        }
    }

    private static int updateBaseline(Options options, PrintStream out) {
        Path baseline = options.requiredSingle("--baseline");
        SchemaBaseline.write(SchemaLoader.loadOrFail(options.required("--schema"), options.baseDir()), baseline);
        out.println("Wrote the schema baseline " + baseline);
        return OK;
    }

    private static int generateClient(Options options, PrintStream out, PrintStream err) {
        Map<String, String> scalars = new LinkedHashMap<>();
        for (String mapping : options.values("--scalar")) {
            int index = mapping.indexOf('=');
            if (index <= 0 || index == mapping.length() - 1) {
                throw new IllegalArgumentException("Invalid scalar mapping, expected <Scalar>=<Java type>: " + mapping);
            }
            scalars.put(mapping.substring(0, index).strip(), mapping.substring(index + 1).strip());
        }
        List<String> packages = options.values("--package");
        List<String> nullabilities = options.values("--nullability");
        List<String> styles = options.values("--style");
        ClientGenerator.Result result = ClientGenerator.generate(new ClientGeneratorConfig(
            options.required("--schema"),
            options.required("--operations"),
            options.requiredSingle("--output-dir"),
            packages.isEmpty() ? ClientGeneratorConfig.DEFAULT_PACKAGE : packages.get(packages.size() - 1),
            options.flag("--serdeable"),
            scalars,
            options.baseDir(),
            NullabilityMode.parse(nullabilities.isEmpty() ? null : nullabilities.get(nullabilities.size() - 1)),
            options.flag("--fail-on-unmapped-scalars"),
            styles.isEmpty() ? ClientGeneratorConfig.DEFAULT_STYLE : styles.get(styles.size() - 1)
        ));
        result.warnings().forEach(warning -> err.println("warning: " + warning));
        out.println("Generated " + result.files().size() + " GraphQL client source file(s)");
        return OK;
    }

    private record Options(Map<String, List<String>> values) {

        private static final List<String> FLAGS = List.of("--allow-breaking", "--write-baseline", "--serdeable",
            "--fail-on-unmapped-scalars");
        private static final List<String> VALUED = List.of("--schema", "--operations", "--base-dir", "--baseline",
            "--report-dir", "--output-dir", "--package", "--scalar", "--nullability", "--style");

        static Options parse(String[] args) {
            Map<String, List<String>> values = new LinkedHashMap<>();
            for (int i = 1; i < args.length; i++) {
                String arg = args[i];
                String value = null;
                int equals = arg.indexOf('=');
                if (arg.startsWith("--") && equals > 0) {
                    value = arg.substring(equals + 1);
                    arg = arg.substring(0, equals);
                }
                if (FLAGS.contains(arg)) {
                    values.computeIfAbsent(arg, key -> new ArrayList<>()).add(value == null ? "true" : value);
                } else if (VALUED.contains(arg)) {
                    if (value == null) {
                        if (i + 1 >= args.length) {
                            throw new IllegalArgumentException("Missing value for " + arg);
                        }
                        value = args[++i];
                    }
                    values.computeIfAbsent(arg, key -> new ArrayList<>()).add(value);
                } else {
                    throw new IllegalArgumentException("Unknown option: " + arg);
                }
            }
            return new Options(values);
        }

        List<String> values(String name) {
            return values.getOrDefault(name, List.of());
        }

        List<Path> paths(String name) {
            return values(name).stream().map(Path::of).toList();
        }

        List<Path> required(String name) {
            List<Path> paths = paths(name);
            if (paths.isEmpty()) {
                throw new IllegalArgumentException("Missing option " + name);
            }
            return paths;
        }

        @Nullable Path single(String name) {
            List<Path> paths = paths(name);
            return paths.isEmpty() ? null : paths.get(paths.size() - 1);
        }

        Path requiredSingle(String name) {
            Path path = single(name);
            if (path == null) {
                throw new IllegalArgumentException("Missing option " + name);
            }
            return path;
        }

        @Nullable Path baseDir() {
            return single("--base-dir");
        }

        boolean flag(String name) {
            List<String> list = values(name);
            return !list.isEmpty() && Boolean.parseBoolean(list.get(list.size() - 1));
        }
    }
}
