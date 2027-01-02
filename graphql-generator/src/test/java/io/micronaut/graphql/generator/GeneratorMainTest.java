package io.micronaut.graphql.generator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeneratorMainTest {

    @TempDir
    Path dir;

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    @Test
    void validate() {
        Fixtures.write(dir, "schema.graphqls", Fixtures.SCHEMA);
        Fixtures.write(dir, "ops/a.graphql", "query A { book(id: 1) { id } }");

        assertEquals(GeneratorMain.OK, run("validate", "--schema", dir.resolve("schema.graphqls").toString(), "--operations", dir.resolve("ops").toString()));

        Fixtures.write(dir, "ops/a.graphql", "query A { book(id: 1) { nope } }");
        assertEquals(GeneratorMain.FAILURE, run("validate", "--schema", dir.resolve("schema.graphqls").toString(),
            "--operations", dir.resolve("ops").toString(), "--base-dir", dir.toString()));
        assertTrue(err().contains("ops/a.graphql:1:25:"), err());
    }

    @Test
    void diffAndBaseline() {
        Path schema = Fixtures.write(dir, "schema.graphqls", "type Query { a: String, b: Int }");
        Path baseline = dir.resolve("graphql/schema-baseline.graphqls");

        assertEquals(GeneratorMain.FAILURE, run("diff", "--schema", schema.toString(), "--baseline", baseline.toString()));
        assertTrue(err().contains("does not exist"), err());
        assertEquals(GeneratorMain.OK, run("update-baseline", "--schema", schema.toString(), "--baseline", baseline.toString()));
        assertTrue(Files.isRegularFile(baseline));

        Fixtures.write(dir, "schema.graphqls", "type Query { a: String }");
        Path reports = dir.resolve("reports");
        assertEquals(GeneratorMain.FAILURE, run("diff", "--schema", schema.toString(), "--baseline", baseline.toString(), "--report-dir", reports.toString()));
        assertTrue(err().contains("[MISSING] Query.b"), err());
        assertTrue(Files.isRegularFile(reports.resolve(GeneratorMain.DIFF_TEXT_REPORT)));
        assertTrue(Files.isRegularFile(reports.resolve(GeneratorMain.DIFF_JSON_REPORT)));
        assertEquals(GeneratorMain.OK, run("diff", "--schema", schema.toString(), "--baseline", baseline.toString(), "--allow-breaking"));
        assertEquals(GeneratorMain.OK, run("diff", "--schema", schema.toString(), "--baseline", baseline.toString(), "--write-baseline"));
        assertEquals(GeneratorMain.OK, run("diff", "--schema", schema.toString(), "--baseline", baseline.toString()));
    }

    @Test
    void generateClient() {
        Fixtures.write(dir, "schema.graphqls", Fixtures.SCHEMA);
        Fixtures.write(dir, "ops/a.graphql", "query A { book(id: 1) { id published } }");

        assertEquals(GeneratorMain.OK, run("generate-client", "--schema", dir.resolve("schema.graphqls").toString(),
            "--operations", dir.resolve("ops").toString(), "--output-dir", dir.resolve("out").toString(),
            "--package", "com.example", "--scalar", "Date=java.time.LocalDate", "--serdeable"));
        String source = Fixtures.read(dir.resolve("out/com/example/AQuery.java"));
        assertTrue(source.contains("@Nullable LocalDate published"), source);
        assertTrue(source.contains("@Serdeable"), source);
        assertTrue(Files.isRegularFile(dir.resolve("out/com/example/package-info.java")));

        assertEquals(GeneratorMain.OK, run("generate-client", "--schema", dir.resolve("schema.graphqls").toString(),
            "--operations", dir.resolve("ops").toString(), "--output-dir", dir.resolve("out-none").toString(),
            "--package", "com.example", "--nullability", "NONE"));
        assertTrue(Files.notExists(dir.resolve("out-none/com/example/package-info.java")));
        assertTrue(Fixtures.read(dir.resolve("out-none/com/example/AQuery.java")).contains("Object published"));

        assertEquals(GeneratorMain.FAILURE, run("generate-client", "--schema", dir.resolve("schema.graphqls").toString(),
            "--operations", dir.resolve("ops").toString(), "--output-dir", dir.resolve("out-fail").toString(),
            "--fail-on-unmapped-scalars"));
    }

    @Test
    void usageErrors() {
        assertEquals(GeneratorMain.USAGE, run());
        assertEquals(GeneratorMain.USAGE, run("nope"));
        assertEquals(GeneratorMain.USAGE, run("validate"));
        assertEquals(GeneratorMain.USAGE, run("validate", "--bogus"));
        assertEquals(GeneratorMain.USAGE, run("generate-client", "--schema", "x", "--operations", "y", "--output-dir", "z", "--scalar", "Date"));
    }

    private int run(String... args) {
        out.reset();
        err.reset();
        return GeneratorMain.run(args, new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    private String err() {
        return err.toString(StandardCharsets.UTF_8);
    }
}
