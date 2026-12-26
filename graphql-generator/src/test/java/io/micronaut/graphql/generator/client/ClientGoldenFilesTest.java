package io.micronaut.graphql.generator.client;

import io.micronaut.graphql.generator.Fixtures;
import io.micronaut.graphql.generator.GoldenFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The sources of the default style, byte for byte.
 */
class ClientGoldenFilesTest {

    private static final Path SOURCES = GoldenFiles.DIRECTORY.resolve("client");

    @TempDir
    Path dir;

    @Test
    void serdeableRecordsWithNullabilityAnnotations() {
        generate(true, Map.of("Date", "java.time.LocalDate", "Book.updated", "java.time.Instant", "Long", "long"),
            NullabilityMode.JSPECIFY);

        GoldenFiles.assertMatches("client/serdeable", dir.resolve("out"));
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), dir.resolve("classes")));
    }

    @Test
    void plainRecords() {
        generate(false, Map.of(), NullabilityMode.NONE);

        GoldenFiles.assertMatches("client/plain", dir.resolve("out"));
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), dir.resolve("classes")));
    }

    private void generate(boolean serdeable, Map<String, String> scalars, NullabilityMode nullability) {
        ClientGenerator.generate(new ClientGeneratorConfig(
            List.of(SOURCES.resolve("schema.graphqls")), List.of(SOURCES.resolve("operations.graphql")),
            dir.resolve("out"), "example.client", serdeable, scalars, null, nullability, false,
            ClientGeneratorConfig.DEFAULT_STYLE));
    }
}
