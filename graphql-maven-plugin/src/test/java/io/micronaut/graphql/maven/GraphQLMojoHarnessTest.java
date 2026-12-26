package io.micronaut.graphql.maven;

import org.apache.maven.api.plugin.testing.InjectMojo;
import org.apache.maven.api.plugin.testing.MojoTest;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Harness-backed tests that load the configuration of each goal from a test POM.
 */
@MojoTest
class GraphQLMojoHarnessTest {

    private static final String POM = "src/test/resources/unit/graphql/pom.xml";

    @Test
    @InjectMojo(goal = "validate", pom = POM)
    void validateConfiguration(ValidateMojo mojo) {
        assertShared(mojo);
        assertTrue(mojo.getOperationsDirectory().toPath().endsWith("src/main/operations"));
        assertTrue(mojo.getReportFile().toPath().endsWith("target/graphql/report.txt"));
        assertEquals(List.of("weather.graphqls"), mojo.getClientSchemaFiles().stream().map(File::getName).toList());
    }

    @Test
    @InjectMojo(goal = "diff", pom = POM)
    void diffConfiguration(DiffMojo mojo) {
        assertShared(mojo);
        assertTrue(mojo.getBaselineFile().toPath().endsWith("schema/baseline.graphqls"));
        assertTrue(mojo.isAllowBreakingChanges());
        assertTrue(mojo.getReportDirectory().toPath().endsWith("target/graphql/reports"));
    }

    @Test
    @InjectMojo(goal = "update-baseline", pom = POM)
    void updateBaselineConfiguration(UpdateBaselineMojo mojo) {
        assertShared(mojo);
        assertTrue(mojo.getBaselineFile().toPath().endsWith("schema/baseline.graphqls"));
    }

    @Test
    @InjectMojo(goal = "generate-client", pom = POM)
    void generateClientConfiguration(GenerateClientMojo mojo) {
        assertShared(mojo);
        assertTrue(mojo.getOperationsDirectory().toPath().endsWith("src/main/operations"));
        assertEquals("example.client", mojo.getPackageName());
        assertEquals(List.of("weather.graphqls"), mojo.getClientSchemaFiles().stream().map(File::getName).toList());
        assertTrue(mojo.isSerdeable());
        assertEquals(Map.of("Date", "java.time.LocalDate", "JSON", "java.util.Map"), mojo.getScalars());
        assertTrue(mojo.getOutputDirectory().toPath().endsWith("target/generated-sources/client"));
    }

    private static void assertShared(AbstractGraphQLMojo mojo) {
        assertNotNull(mojo);
        assertTrue(mojo.getSchemaDirectory().toPath().endsWith("src/main/graphql-schema"));
        assertEquals(List.of("schema.graphqls"), mojo.getSchemaFiles().stream().map(File::getName).toList());
        assertTrue(mojo.isCodeFirst());
        assertEquals("books-api", mojo.getModuleId());
        assertEquals("META-INF/micronaut/graphql/generated/books_api_48f15ec5/schema.graphqls", mojo.getGeneratedSchemaPath());
        assertTrue(mojo.isSkip());
    }
}
