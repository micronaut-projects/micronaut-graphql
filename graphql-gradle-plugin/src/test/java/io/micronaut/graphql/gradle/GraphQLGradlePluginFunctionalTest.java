package io.micronaut.graphql.gradle;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Functional tests of the {@code io.micronaut.graphql} plugin with Gradle TestKit.
 */
class GraphQLGradlePluginFunctionalTest {

    private static final String SCHEMA = """
        type Query {
          "Finds a book"
          book(id: ID!): Book
          books(genre: Genre): [Book!]!
        }
        type Mutation {
          addBook(input: BookInput!): Book!
        }
        type Book {
          id: ID!
          title: String!
          genre: Genre
          published: Date
        }
        enum Genre { FICTION SCIENCE }
        input BookInput { title: String!, genre: Genre }
        scalar Date
        """;

    private static final String PLUGINS = """
        plugins {
            id 'java'
            id 'io.micronaut.graphql'
        }
        """;

    // the generator class path of the tests, instead of resolving io.micronaut.graphql:micronaut-graphql-generator
    private static final String GENERATOR = "\ndependencies {\n    graphqlGenerator files(" + String.join(", ",
        Arrays.stream(System.getProperty("graphql.generator.classpath").split(File.pathSeparator))
            .map(path -> "'" + path + "'")
            .toList()) + ")\n}\nplugins.withId('java') {\n    dependencies {\n        compileOnly files(" + String.join(", ",
        Arrays.stream(System.getProperty("graphql.jspecify.classpath").split(File.pathSeparator))
            .filter(path -> !path.isEmpty())
            .map(path -> "'" + path + "'")
            .toList()) + ")\n    }\n}\n";

    private static final String BUILD = PLUGINS + GENERATOR;

    private static final String CODE_FIRST_SCHEMA = "META-INF/micronaut/graphql/generated/0123456789abcdef/schema.graphqls";

    @TempDir
    Path projectDir;

    @Test
    void validatePassesAndIsUpToDate() {
        write("build.gradle", BUILD);
        write("src/main/resources/graphql/schema.graphqls", SCHEMA);
        write("src/main/graphql/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id title } }");

        BuildResult result = run("graphqlValidate");

        assertEquals(TaskOutcome.SUCCESS, result.task(":graphqlValidate").getOutcome());
        String report = read("build/reports/graphql/validation.txt");
        assertTrue(report.contains("1 schema file(s), 1 operation file(s), 0 problem(s)"), report);
        assertEquals(TaskOutcome.UP_TO_DATE, run("graphqlValidate").task(":graphqlValidate").getOutcome());

        write("src/main/graphql/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id } }");
        assertEquals(TaskOutcome.SUCCESS, run("graphqlValidate").task(":graphqlValidate").getOutcome());
    }

    @Test
    void validateFailsWithTheLocationOfEachProblem() {
        write("build.gradle", BUILD);
        write("src/main/resources/graphql/schema.graphqls", SCHEMA);
        write("src/main/graphql/book.graphql", "query GetBook {\n  book(id: 1) {\n    isbn\n  }\n}\n");

        BuildResult result = runAndFail("check");

        assertEquals(TaskOutcome.FAILED, result.task(":graphqlValidate").getOutcome());
        assertTrue(result.getOutput().contains("GraphQL validation failed with 1 problem(s):"), result.getOutput());
        assertTrue(result.getOutput().contains("src/main/graphql/book.graphql:3:5: Validation error (FieldUndefined@[book/isbn])"), result.getOutput());

        write("src/main/graphql/book.graphql", "query GetBook { book(id: 1) { id } }");
        write("src/main/resources/graphql/schema.graphqls", SCHEMA.replace("title: String!", "title String!"));
        result = runAndFail("graphqlValidate");
        assertTrue(result.getOutput().contains("src/main/resources/graphql/schema.graphqls:11:9:"), result.getOutput());
    }

    @Test
    void noSchemaMeansNoSource() {
        write("build.gradle", BUILD);

        BuildResult result = run("check");

        assertEquals(TaskOutcome.NO_SOURCE, result.task(":graphqlValidate").getOutcome());
        // the onlyIf condition (no baseline) applies before the empty sources
        assertEquals(TaskOutcome.SKIPPED, result.task(":graphqlDiff").getOutcome());
        // runs without operations, to delete what it generated before: with nothing to delete, it generates nothing
        assertEquals(TaskOutcome.SUCCESS, result.task(":graphqlGenerateClient").getOutcome());
        assertFalse(Files.exists(projectDir.resolve("build/generated/sources/graphql-client/example")));

        result = run("check");
        assertEquals(TaskOutcome.UP_TO_DATE, result.task(":graphqlGenerateClient").getOutcome());
    }

    @Test
    void diffDetectsBreakingChangesAgainstTheBaseline() {
        write("build.gradle", BUILD);
        write("src/main/resources/graphql/schema.graphqls", SCHEMA);

        BuildResult result = run("check");
        assertEquals(TaskOutcome.SKIPPED, result.task(":graphqlDiff").getOutcome(), "no baseline yet");

        result = run("graphqlUpdateBaseline");
        assertEquals(TaskOutcome.SUCCESS, result.task(":graphqlUpdateBaseline").getOutcome());
        String baseline = read("graphql/schema-baseline.graphqls");
        assertTrue(baseline.contains("type Book {"), baseline);

        result = run("check");
        assertEquals(TaskOutcome.SUCCESS, result.task(":graphqlDiff").getOutcome());

        write("src/main/resources/graphql/schema.graphqls", SCHEMA
            .replace("  published: Date\n", "")
            .replace("enum Genre { FICTION SCIENCE }", "enum Genre { FICTION SCIENCE POETRY }"));
        result = runAndFail("check");
        assertEquals(TaskOutcome.FAILED, result.task(":graphqlDiff").getOutcome());
        assertTrue(result.getOutput().contains("1 breaking, 1 dangerous, 0 safe"), result.getOutput());
        assertTrue(result.getOutput().contains("[MISSING] Book.published"), result.getOutput());
        assertTrue(result.getOutput().contains("run the graphqlUpdateBaseline task"), result.getOutput());
        String json = read("build/reports/graphql/diff/schema-diff.json");
        assertTrue(json.contains("\"breaking\": 1"), json);
        assertTrue(Files.isRegularFile(projectDir.resolve("build/reports/graphql/diff/schema-diff.txt")));

        write("build.gradle", BUILD + "\ngraphql { allowBreakingChanges = true }\n");
        result = run("graphqlDiff");
        assertEquals(TaskOutcome.SUCCESS, result.task(":graphqlDiff").getOutcome());

        write("build.gradle", BUILD);
        run("graphqlUpdateBaseline");
        assertFalse(read("graphql/schema-baseline.graphqls").contains("published"));
        assertEquals(TaskOutcome.SUCCESS, run("graphqlDiff").task(":graphqlDiff").getOutcome());
    }

    @Test
    void diffReportsTheRemovalOfTheWholeSchema() {
        write("build.gradle", BUILD);
        write("src/main/resources/graphql/schema.graphqls", SCHEMA);
        run("graphqlUpdateBaseline");
        assertEquals(TaskOutcome.SUCCESS, run("check").task(":graphqlDiff").getOutcome());

        delete("src/main/resources/graphql/schema.graphqls");
        BuildResult result = runAndFail("check");

        assertEquals(TaskOutcome.FAILED, result.task(":graphqlDiff").getOutcome());
        assertTrue(result.getOutput().contains("[MISSING] Query: The new API has no schema files, so it is missing the type 'Query'"), result.getOutput());
        assertTrue(result.getOutput().contains("If the API was removed on purpose, delete the baseline graphql/schema-baseline.graphqls."), result.getOutput());
        assertTrue(read("build/reports/graphql/diff/schema-diff.json").contains("\"breaking\": 6"));
    }

    @Test
    void updatingTheBaselineWithoutASchemaKeepsTheBaseline() {
        write("build.gradle", BUILD);
        write("src/main/resources/graphql/schema.graphqls", SCHEMA);
        run("graphqlUpdateBaseline");
        String baseline = read("graphql/schema-baseline.graphqls");

        // Gradle deletes the previous outputs of a task that it skips for having no sources
        delete("src/main/resources/graphql/schema.graphqls");
        BuildResult result = run("graphqlUpdateBaseline");

        assertTrue(result.getOutput().contains("No GraphQL schema files: the baseline graphql/schema-baseline.graphqls is kept"),
            result.getOutput());
        assertEquals(baseline, read("graphql/schema-baseline.graphqls"));
        result = runAndFail("check");
        assertTrue(result.getOutput().contains("[MISSING] Query: The new API has no schema files"), result.getOutput());

        // the same with a schema file configured explicitly, whose path stays in the collection
        write("build.gradle", BUILD + "\ngraphql { schemaFiles.setFrom(file('schema/api.graphqls')) }\n");
        write("schema/api.graphqls", SCHEMA);
        run("graphqlUpdateBaseline");
        delete("schema/api.graphqls");
        result = run("graphqlUpdateBaseline");
        assertTrue(result.getOutput().contains("No GraphQL schema files: the baseline graphql/schema-baseline.graphqls is kept"),
            result.getOutput());
        assertEquals(baseline, read("graphql/schema-baseline.graphqls"));
    }

    @Test
    void diffReportsShowTheMovedBaseline() {
        write("build.gradle", BUILD);
        write("src/main/resources/graphql/schema.graphqls", SCHEMA);
        run("graphqlUpdateBaseline");
        assertEquals(TaskOutcome.SUCCESS, run("graphqlDiff").task(":graphqlDiff").getOutcome());
        assertTrue(read("build/reports/graphql/diff/schema-diff.txt").contains("against graphql/schema-baseline.graphqls:"));

        // the same baseline at another path
        write("api/baseline.graphqls", read("graphql/schema-baseline.graphqls"));
        delete("graphql/schema-baseline.graphqls");
        write("build.gradle", BUILD + "\ngraphql { baselineFile = file('api/baseline.graphqls') }\n");
        BuildResult result = run("graphqlDiff");

        assertEquals(TaskOutcome.SUCCESS, result.task(":graphqlDiff").getOutcome());
        assertTrue(read("build/reports/graphql/diff/schema-diff.txt").contains("against api/baseline.graphqls:"));
        assertTrue(read("build/reports/graphql/diff/schema-diff.json").contains("\"baseline\": \"api/baseline.graphqls\""));
    }

    @Test
    void validatesTheOperationsAgainstTheClientSchema() {
        write("build.gradle", BUILD + """

            graphql {
                client {
                    schemaFiles.setFrom(file('remote/weather.graphqls'))
                    serdeable = false
                }
            }
            """);
        write("src/main/resources/graphql/schema.graphqls", SCHEMA);
        write("remote/weather.graphqls", "type Query { weather(city: String!): Weather }\ntype Weather { temperature: Float }\n");
        write("src/main/graphql/weather.graphql", "query Weather($city: String!) { weather(city: $city) { temperature } }");

        BuildResult result = run("check", "compileJava");

        assertEquals(TaskOutcome.SUCCESS, result.task(":graphqlValidate").getOutcome());
        assertEquals(TaskOutcome.SUCCESS, result.task(":graphqlGenerateClient").getOutcome());
        assertTrue(read("build/reports/graphql/validation.txt").contains("2 schema file(s), 1 operation file(s), 0 problem(s)"));

        // the operations are not valid against the schema of the server
        write("src/main/graphql/weather.graphql", "query Weather { book(id: 1) { id } }");
        result = runAndFail("graphqlValidate");
        assertTrue(result.getOutput().contains("src/main/graphql/weather.graphql:1:17: Validation error (FieldUndefined@[book])"), result.getOutput());

        // the schema of the server is still validated
        write("src/main/graphql/weather.graphql", "query Weather($city: String!) { weather(city: $city) { temperature } }");
        write("src/main/resources/graphql/schema.graphqls", SCHEMA.replace("title: String!", "title String!"));
        result = runAndFail("graphqlValidate");
        assertTrue(result.getOutput().contains("src/main/resources/graphql/schema.graphqls:11:9:"), result.getOutput());

        // a project without a schema of its own validates its operations against the client schema
        delete("src/main/resources/graphql/schema.graphqls");
        result = run("graphqlValidate");
        assertEquals(TaskOutcome.SUCCESS, result.task(":graphqlValidate").getOutcome());
        assertTrue(read("build/reports/graphql/validation.txt").contains("1 schema file(s), 1 operation file(s), 0 problem(s)"));
    }

    @Test
    void removingTheClientSchemaRemovesTheGeneratedSources() {
        write("build.gradle", BUILD + "\ngraphql { client { packageName = 'example.client'; serdeable = false } }\n");
        write("src/main/resources/graphql/schema.graphqls", SCHEMA);
        write("src/main/graphql/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id title } }");
        Path generated = projectDir.resolve("build/generated/sources/graphql-client/example/client/GetBookQuery.java");

        run("compileJava");
        assertTrue(Files.isRegularFile(generated));

        // no clean in between
        delete("src/main/resources/graphql/schema.graphqls");
        BuildResult result = run("compileJava");

        assertEquals(TaskOutcome.SUCCESS, result.task(":graphqlGenerateClient").getOutcome());
        assertFalse(Files.exists(generated));
        assertFalse(Files.exists(projectDir.resolve("build/classes/java/main/example/client/GetBookQuery.class")));
        assertTrue(result.getOutput().contains("No GraphQL client schema files for the 1 operation file(s)"), result.getOutput());

        // the same when the operations are removed
        write("src/main/resources/graphql/schema.graphqls", SCHEMA);
        run("compileJava");
        assertTrue(Files.isRegularFile(generated));
        delete("src/main/graphql/book.graphql");
        result = run("compileJava");
        assertEquals(TaskOutcome.SUCCESS, result.task(":graphqlGenerateClient").getOutcome());
        assertFalse(Files.exists(generated));
        assertFalse(result.getOutput().contains("No GraphQL client schema files"), result.getOutput());

        // a source that replaces a generated file is the developer's: removing the last operation and the
        // schema deletes only what the generator wrote
        write("src/main/graphql/book.graphql", "query GetBook($id: ID!, $genre: Genre) { book(id: $id) { id title } books(genre: $genre) { id } }");
        run("compileJava");
        assertTrue(Files.isRegularFile(generated));
        Path other = generated.resolveSibling("Genre.java");
        assertTrue(Files.isRegularFile(other));
        write("build/generated/sources/graphql-client/example/client/GetBookQuery.java",
            "package example.client;\n\npublic record GetBookQuery(String id) {\n}\n");
        delete("src/main/graphql/book.graphql");
        delete("src/main/resources/graphql/schema.graphqls");
        result = run("compileJava");
        assertEquals(TaskOutcome.SUCCESS, result.task(":graphqlGenerateClient").getOutcome());
        assertTrue(Files.isRegularFile(generated));
        assertTrue(read("build/generated/sources/graphql-client/example/client/GetBookQuery.java").startsWith("package example.client;"));
        assertFalse(Files.exists(other));
    }

    @Test
    void aConfiguredClientSchemaThatDoesNotExistFails() {
        write("build.gradle", BUILD + """

            graphql {
                client {
                    schemaFiles.setFrom(file('remote/wether.graphqls'))
                }
            }
            """);
        // the operation is valid against the schema of the server, which it does not target
        write("src/main/resources/graphql/schema.graphqls", SCHEMA);
        write("src/main/graphql/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id title } }");

        BuildResult result = runAndFail("--continue", "graphqlValidate", "graphqlGenerateClient");

        assertEquals(TaskOutcome.FAILED, result.task(":graphqlValidate").getOutcome());
        assertEquals(TaskOutcome.FAILED, result.task(":graphqlGenerateClient").getOutcome());
        assertEquals(2, result.getOutput().split("> [^\n]*\n[^\n]*No GraphQL schema files found in \\[[^\n]*wether.graphqls\\]", -1).length - 1, result.getOutput());

        // next to a file that exists, which has all the operation needs
        write("remote/books.graphqls", SCHEMA);
        write("build.gradle", BUILD + """

            graphql {
                client {
                    schemaFiles.setFrom(file('remote/books.graphqls'), file('remote/wether.graphqls'))
                }
            }
            """);

        result = runAndFail("--continue", "graphqlValidate", "graphqlGenerateClient");

        assertEquals(TaskOutcome.FAILED, result.task(":graphqlValidate").getOutcome());
        assertEquals(TaskOutcome.FAILED, result.task(":graphqlGenerateClient").getOutcome());
        assertEquals(2, result.getOutput().split("> [^\n]*\n[^\n]*No GraphQL schema files found in \\[[^\n,]*wether.graphqls\\]", -1).length - 1, result.getOutput());
    }

    @Test
    void aSchemaPathWithoutSdlFilesThatIsAddedAfterASuccessfulBuildFails() throws IOException {
        write("src/main/graphql/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id title } }");
        write("api/books.graphqls", SCHEMA);
        write("graphql/schema-baseline.graphqls", SCHEMA);
        Files.createDirectories(projectDir.resolve("api/empty"));
        String configuration = BUILD + "\ngraphql { schemaFiles.setFrom(%s) }\n";
        String[] tasks = {"--continue", "graphqlValidate", "graphqlDiff", "graphqlGenerateClient"};

        // a directory without SDL files, and a mistyped file
        for (String added : List.of("api/empty", "api/wether.graphqls")) {
            write("build.gradle", configuration.formatted("file('api/books.graphqls')"));
            run(tasks);
            assertEquals(3, run(tasks).getTasks().stream().filter(task -> task.getOutcome() == TaskOutcome.UP_TO_DATE).count());

            write("build.gradle", configuration.formatted("file('api/books.graphqls'), file('" + added + "')"));
            BuildResult result = runAndFail(tasks);

            for (String task : List.of(":graphqlValidate", ":graphqlDiff", ":graphqlGenerateClient")) {
                assertEquals(TaskOutcome.FAILED, result.task(task).getOutcome(), added + " " + task);
            }
            assertTrue(result.getOutput().contains("No GraphQL schema files found in [" + projectDir.toRealPath().resolve(added) + "]"), result.getOutput());
        }

        // the directory gets a file
        write("build.gradle", configuration.formatted("file('api/books.graphqls'), file('api/empty')"));
        write("api/empty/more.graphqls", "extend type Query { more: String }");
        run("graphqlValidate", "graphqlGenerateClient");
    }

    @Test
    void movingTheLastSdlFileOutOfASchemaDirectoryFails() throws IOException {
        write("build.gradle", BUILD + "\ngraphql { schemaFiles.setFrom(file('api/books'), file('api/more')) }\n");
        write("src/main/graphql/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id title } }");
        write("graphql/schema-baseline.graphqls", SCHEMA);
        write("api/books/books.graphqls", SCHEMA);
        write("api/more/more.graphqls", "extend type Query { more: String }");
        String[] tasks = {"--continue", "graphqlValidate", "graphqlDiff", "graphqlGenerateClient"};
        run(tasks);
        assertEquals(3, run(tasks).getTasks().stream().filter(task -> task.getOutcome() == TaskOutcome.UP_TO_DATE).count());

        // the name and the content of each file, and the directories, stay as they were
        Files.move(projectDir.resolve("api/more/more.graphqls"), projectDir.resolve("api/books/more.graphqls"));
        BuildResult result = runAndFail(tasks);

        for (String task : List.of(":graphqlValidate", ":graphqlDiff", ":graphqlGenerateClient")) {
            assertEquals(TaskOutcome.FAILED, result.task(task).getOutcome(), task);
        }
        assertTrue(result.getOutput().contains("No GraphQL schema files found in [" + projectDir.toRealPath().resolve("api/more") + "]"), result.getOutput());
    }

    @Test
    void schemaFilesOutsideTheProjectDoNotTieTheBuildCacheToADirectory() throws IOException {
        String configuration = BUILD + "\ngraphql { schemaFiles.setFrom(file('../api')) }\n";
        for (String checkout : List.of("one", "two")) {
            write(checkout + "/api/books.graphqls", SCHEMA);
            write(checkout + "/app/build.gradle", configuration);
            write(checkout + "/app/settings.gradle", "rootProject.name = 'test'\nbuildCache { local { directory = file('../../build-cache') } }\n");
        }

        assertEquals(TaskOutcome.SUCCESS, runner("--build-cache", "graphqlValidate").withProjectDir(projectDir.resolve("one/app").toFile())
            .build().task(":graphqlValidate").getOutcome());
        assertEquals(TaskOutcome.FROM_CACHE, runner("--build-cache", "graphqlValidate").withProjectDir(projectDir.resolve("two/app").toFile())
            .build().task(":graphqlValidate").getOutcome());
    }

    @Test
    void generatedClientRecordsCompileWithTheProject() {
        write("build.gradle", BUILD + """

            graphql {
                client {
                    packageName = 'example.client'
                    serdeable = false
                    scalars = [Date: 'java.time.LocalDate']
                }
            }
            """);
        write("src/main/resources/graphql/schema.graphqls", SCHEMA);
        write("src/main/graphql/book.graphql", """
            query GetBook($id: ID!) { book(id: $id) { ...BookFields } }
            mutation AddBook($input: BookInput!) { addBook(input: $input) { id genre } }
            """);
        write("src/main/graphql/fragments.graphql", "fragment BookFields on Book { id title published }");
        write("src/main/java/example/Main.java", """
            package example;

            import example.client.AddBookMutation;
            import example.client.BookInput;
            import example.client.Genre;
            import example.client.GetBookQuery;

            public class Main {
                public static void main(String[] args) {
                    GetBookQuery data = new GetBookQuery(new GetBookQuery.Book("1", "Dune", java.time.LocalDate.of(1965, 8, 1)));
                    AddBookMutation.Variables variables = new AddBookMutation.Variables(new BookInput("Dune", Genre.FICTION));
                    System.out.println(data.book().title() + " " + variables.input().genre() + " " + GetBookQuery.OPERATION_NAME);
                }
            }
            """);

        BuildResult result = run("compileJava");

        assertEquals(TaskOutcome.SUCCESS, result.task(":graphqlGenerateClient").getOutcome());
        assertEquals(TaskOutcome.SUCCESS, result.task(":compileJava").getOutcome());
        assertTrue(Files.isRegularFile(projectDir.resolve("build/generated/sources/graphql-client/example/client/GetBookQuery.java")));
        assertTrue(Files.isRegularFile(projectDir.resolve("build/classes/java/main/example/client/GetBookQuery$Book.class")));

        result = run("compileJava");
        assertEquals(TaskOutcome.UP_TO_DATE, result.task(":graphqlGenerateClient").getOutcome());
        assertEquals(TaskOutcome.UP_TO_DATE, result.task(":compileJava").getOutcome());
    }

    @Test
    void theScalarsOfAProjectThatTheProjectDependsOnAreFound() {
        write("settings.gradle", "rootProject.name = 'scalars'\ninclude 'types'\n");
        write("types/build.gradle", "plugins { id 'java-library' }\n");
        write("types/src/main/java/example/types/Day.java", "package example.types;\n\npublic record Day(String text) {\n}\n");
        write("types/src/main/resources/META-INF/micronaut/graphql/scalars.properties", "example.types.Day=Date\n");
        write("build.gradle", BUILD + """

            dependencies {
                implementation project(':types')
            }
            graphql {
                client {
                    packageName = 'example.client'
                    serdeable = false
                    failOnUnmappedScalars = true
                }
            }
            """);
        write("src/main/resources/graphql/schema.graphqls", SCHEMA);
        write("src/main/graphql/book.graphql", "query GetBook($id: ID!) { book(id: $id) { published } }");

        BuildResult result = run("compileJava", "--configuration-cache");

        assertEquals(TaskOutcome.SUCCESS, result.task(":compileJava").getOutcome());
        String source = read("build/generated/sources/graphql-client/example/client/GetBookQuery.java");
        assertTrue(source.contains("Day published"), source);
    }

    @Test
    void reusesTheConfigurationCacheAndBuildCache() {
        write("settings.gradle", "rootProject.name = 'cc'\nbuildCache { local { directory = new File(rootDir, 'build-cache') } }\n");
        write("build.gradle", BUILD + "\ngraphql { client { packageName = 'example.client'; serdeable = false } }\n");
        write("src/main/resources/graphql/schema.graphqls", SCHEMA);
        write("src/main/graphql/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id title } }");
        run("graphqlUpdateBaseline");

        BuildResult first = run("--configuration-cache", "--build-cache", "check", "compileJava");
        assertTrue(first.getOutput().contains("Configuration cache entry stored"), first.getOutput());
        assertEquals(TaskOutcome.SUCCESS, first.task(":graphqlValidate").getOutcome());
        assertEquals(TaskOutcome.SUCCESS, first.task(":graphqlDiff").getOutcome());
        assertEquals(TaskOutcome.SUCCESS, first.task(":graphqlGenerateClient").getOutcome());

        BuildResult second = run("--configuration-cache", "--build-cache", "check", "compileJava");
        assertTrue(second.getOutput().contains("Reusing configuration cache"), second.getOutput());
        assertEquals(TaskOutcome.UP_TO_DATE, second.task(":graphqlValidate").getOutcome());
        assertEquals(TaskOutcome.UP_TO_DATE, second.task(":graphqlDiff").getOutcome());
        assertEquals(TaskOutcome.UP_TO_DATE, second.task(":graphqlGenerateClient").getOutcome());

        BuildResult fromCache = run("--configuration-cache", "--build-cache", "clean", "check", "compileJava");
        assertEquals(TaskOutcome.FROM_CACHE, fromCache.task(":graphqlValidate").getOutcome());
        assertEquals(TaskOutcome.FROM_CACHE, fromCache.task(":graphqlDiff").getOutcome());
        assertEquals(TaskOutcome.FROM_CACHE, fromCache.task(":graphqlGenerateClient").getOutcome());
    }

    @Test
    void rejectsOutputDirectoryOverlappingSourcesOrInputs() {
        write("src/main/resources/graphql/schema.graphqls", SCHEMA);
        write("src/main/graphql/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id title } }");
        Path userJava = projectDir.resolve("src/main/java/KeepMe.java");
        write("src/main/java/KeepMe.java", "public class KeepMe {}\n");

        write("build.gradle", BUILD + "\ngraphql { client { packageName = 'example.client'; outputDirectory = layout.projectDirectory.dir('src/main/java') } }\n");
        BuildResult result = runAndFail("graphqlGenerateClient");
        assertEquals(TaskOutcome.FAILED, result.task(":graphqlGenerateClient").getOutcome());
        assertTrue(result.getOutput().contains("must not overlap the source directory"), result.getOutput());
        assertTrue(Files.isRegularFile(userJava));

        write("build.gradle", BUILD + "\ngraphql { client { packageName = 'example.client'; outputDirectory = layout.projectDirectory.dir('src/main/graphql') } }\n");
        result = runAndFail("graphqlGenerateClient");
        assertEquals(TaskOutcome.FAILED, result.task(":graphqlGenerateClient").getOutcome());
        assertTrue(result.getOutput().contains("must not overlap"), result.getOutput());
    }

    @Test
    void rejectsAnOverlappingOutputDirectoryWhenTheBuildCacheHasTheOutput() {
        write("settings.gradle", "rootProject.name = 'test'\nbuildCache { local { directory = new File(rootDir, 'build-cache') } }\n");
        write("src/main/resources/graphql/schema.graphqls", SCHEMA);
        write("operations/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id title } }");
        String build = BUILD + "\ngraphql { operationFiles.setFrom(file('operations')); client { packageName = 'example.client'%s } }\n";
        write("build.gradle", build.formatted(""));
        assertEquals(TaskOutcome.SUCCESS, run("--build-cache", "graphqlGenerateClient").task(":graphqlGenerateClient").getOutcome());

        // the sources are the same in any directory, so that a cached output fits each of them
        write("build.gradle", build.formatted("; outputDirectory = layout.projectDirectory.dir('generated')"));
        assertEquals(TaskOutcome.FROM_CACHE, run("--build-cache", "graphqlGenerateClient").task(":graphqlGenerateClient").getOutcome());

        Map.of("src/generated", "must not overlap the source directory", "operations/generated", "must not overlap operation input")
            .forEach((directory, message) -> {
                write("build.gradle", build.formatted("; outputDirectory = layout.projectDirectory.dir('" + directory + "')"));
                BuildResult result = runAndFail("--build-cache", "graphqlGenerateClient");
                assertEquals(TaskOutcome.FAILED, result.task(":graphqlGenerateClient").getOutcome());
                assertTrue(result.getOutput().contains(message), result.getOutput());
                assertFalse(Files.exists(projectDir.resolve(directory + "/example")));
            });
    }

    @Test
    void rejectsAnOutputDirectoryThatOverlapsTheSourcesThroughASymbolicLink() throws IOException {
        write("sources/main/resources/graphql/schema.graphqls", SCHEMA);
        write("sources/main/graphql/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id title } }");
        Files.createDirectories(projectDir.resolve("sources/generated"));
        Files.createSymbolicLink(projectDir.resolve("src"), projectDir.resolve("sources"));
        Files.createSymbolicLink(projectDir.resolve("link"), projectDir.resolve("src/generated"));

        // the second does not exist yet
        assertOutputDirectoriesOverlapTheSources("sources/generated", "sources/other/java", "link");
    }

    @Test
    void rejectsAnOutputDirectoryThatOverlapsALinkedDirectoryOfTheSources() throws IOException {
        write("src/main/resources/graphql/schema.graphqls", SCHEMA);
        write("src/main/graphql/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id title } }");
        Files.createDirectories(projectDir.resolve("shared/generated"));
        Files.createSymbolicLink(projectDir.resolve("src/main/java"), projectDir.resolve("shared"));
        Files.createSymbolicLink(projectDir.resolve("link"), projectDir.resolve("src/main/java/generated"));
        // a package, whose link is not looked for: only the path through src is refused
        Files.createDirectories(projectDir.resolve("src/main/kotlin/example"));
        Files.createSymbolicLink(projectDir.resolve("src/main/kotlin/example/shared"), Files.createDirectories(projectDir.resolve("package")));

        assertOutputDirectoriesOverlapTheSources("src/main/java/generated", "src/main/java/other", "shared/generated", "link",
            "src/main/kotlin/example/shared/generated");
    }

    private void assertOutputDirectoriesOverlapTheSources(String... directories) {
        for (String directory : directories) {
            write("build.gradle", BUILD + "\ngraphql { client { packageName = 'example.client'; outputDirectory = layout.projectDirectory.dir('"
                + directory + "') } }\n");
            BuildResult result = runAndFail("graphqlGenerateClient");
            assertEquals(TaskOutcome.FAILED, result.task(":graphqlGenerateClient").getOutcome());
            assertTrue(result.getOutput().contains("must not overlap the source directory"), result.getOutput());
            assertFalse(Files.exists(projectDir.resolve(directory + "/example")));
        }
    }

    @Test
    void nullabilityNoneCompilesWithoutJspecifyAndSupportsTypeFieldScalarOverride() {
        String noJspecifyDeps = "\ndependencies {\n    graphqlGenerator files(" + String.join(", ",
            Arrays.stream(System.getProperty("graphql.generator.classpath").split(File.pathSeparator))
                .map(path -> "'" + path + "'")
                .toList()) + ")\n}\n";
        write("build.gradle", PLUGINS + noJspecifyDeps + """
            graphql {
                client {
                    packageName = 'example.client'
                    serdeable = false
                    nullability = 'NONE'
                    scalars = [Date: 'java.time.LocalDate', 'Book.published': 'java.time.Instant']
                }
            }
            """);
        write("src/main/resources/graphql/schema.graphqls", SCHEMA);
        write("src/main/graphql/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id published } }");

        BuildResult result = run("compileJava");

        assertEquals(TaskOutcome.SUCCESS, result.task(":graphqlGenerateClient").getOutcome());
        assertEquals(TaskOutcome.SUCCESS, result.task(":compileJava").getOutcome());
        assertFalse(Files.exists(projectDir.resolve("build/generated/sources/graphql-client/example/client/package-info.java")));
        String source = read("build/generated/sources/graphql-client/example/client/GetBookQuery.java");
        assertTrue(source.contains("Instant published"), source);
        assertFalse(source.contains("Nullable"), source);
    }

    @Test
    void codeFirstKeepsTheClientSchemaFilesSetExplicitly() {
        // the client calls another API, whose schema codeFirst() must not replace, whatever the order
        String client = "client { packageName = 'example.client'; schemaFiles.setFrom('src/client/remote.graphqls') }";
        for (String graphql : List.of("graphql { " + client + "\n codeFirst() }", "graphql { codeFirst()\n " + client + " }")) {
            write("build.gradle", BUILD + "\n" + graphql + "\n");
            write("src/client/remote.graphqls", SCHEMA);
            write("src/main/graphql/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id title } }");

            BuildResult result = run("graphqlGenerateClient");

            assertEquals(TaskOutcome.SUCCESS, result.task(":graphqlGenerateClient").getOutcome(), graphql);
            assertTrue(Files.isRegularFile(projectDir.resolve("build/generated/sources/graphql-client/example/client/GetBookQuery.java")), graphql);
            run("clean");
        }
    }

    @Test
    void codeFirstReadsTheSchemaGeneratedByTheCompilation() {
        // stands in for the annotation processor, which writes the schema of the module next to the classes
        write("build.gradle", BUILD + """

            graphql {
                codeFirst()
            }

            tasks.named('compileJava') {
                def schema = destinationDirectory.file('%s')
                doLast {
                    def file = schema.get().asFile
                    file.parentFile.mkdirs()
                    file.text = 'type Query { hello: String }\\n'
                }
            }
            """.formatted(CODE_FIRST_SCHEMA));
        write("src/main/java/example/Api.java", "package example;\npublic class Api {}\n");
        write("src/main/graphql/hello.graphql", "query Hello { hello }");

        BuildResult result = run("--configuration-cache", "graphqlValidate", "compileJava");

        assertEquals(TaskOutcome.SUCCESS, result.task(":compileJava").getOutcome());
        assertEquals(TaskOutcome.SUCCESS, result.task(":graphqlValidate").getOutcome());
        // the client generation does not read the compiled schema, which would be a cycle, and has no schema of its own
        assertEquals(TaskOutcome.SUCCESS, result.task(":graphqlGenerateClient").getOutcome());
        assertFalse(Files.exists(projectDir.resolve("build/generated/sources/graphql-client/graphql/client/HelloQuery.java")));
        assertTrue(read("build/reports/graphql/validation.txt").contains("1 schema file(s), 1 operation file(s), 0 problem(s)"));

        result = run("--configuration-cache", "graphqlValidate", "compileJava");
        assertTrue(result.getOutput().contains("Reusing configuration cache"), result.getOutput());
        assertEquals(TaskOutcome.UP_TO_DATE, result.task(":graphqlValidate").getOutcome());

        write("src/main/graphql/hello.graphql", "query Hello { bye }");
        result = runAndFail("--configuration-cache", "graphqlValidate");
        assertTrue(result.getOutput().contains("src/main/graphql/hello.graphql:1:15:"), result.getOutput());

        result = run("graphqlUpdateBaseline");
        assertEquals(TaskOutcome.SUCCESS, result.task(":graphqlUpdateBaseline").getOutcome());
        assertTrue(read("graphql/schema-baseline.graphqls").contains("hello: String"));
    }

    @Test
    void codeFirstReadsTheSchemaOfTheConfiguredModule() {
        write("build.gradle", BUILD + """

            graphql {
                codeFirst()
            }

            tasks.named('compileJava') {
                options.compilerArgs.add('-Amicronaut.graphql.module=books-api')
                def classes = destinationDirectory
                doLast {
                    def books = classes.file('META-INF/micronaut/graphql/generated/books_api_48f15ec5/schema.graphqls').get().asFile
                    books.parentFile.mkdirs()
                    books.text = 'type Query { books: [String] }\\n'
                    // the schema of another module, such as a stale one, is not read
                    def other = classes.file('%s').get().asFile
                    other.parentFile.mkdirs()
                    other.text = 'type Query { other: String }\\n'
                }
            }

            tasks.register('printSchemaPath') {
                def path = graphql.generatedSchemaPath
                doLast { println("schema path: " + path.get()) }
            }
            """.formatted(CODE_FIRST_SCHEMA));
        write("src/main/java/example/Api.java", "package example;\npublic class Api {}\n");
        write("src/main/graphql/books.graphql", "query Books { books }");

        BuildResult result = run("graphqlValidate", "printSchemaPath");

        assertTrue(result.getOutput().contains("schema path: META-INF/micronaut/graphql/generated/books_api_48f15ec5/schema.graphqls"), result.getOutput());
        assertTrue(read("build/reports/graphql/validation.txt").contains("1 schema file(s)"));
    }

    @Test
    void codeFirstReadsTheSchemaGeneratedByKsp() {
        // stands in for the KSP plugin, which writes the resources of the Micronaut processor to build/generated/ksp
        write("fake-ksp/settings.gradle", "rootProject.name = 'fake-ksp'\n");
        write("fake-ksp/build.gradle", "plugins { id 'groovy-gradle-plugin' }\n");
        write("fake-ksp/src/main/groovy/com.google.devtools.ksp.gradle", """
            def schema = layout.buildDirectory.file('generated/ksp/main/resources/%s')
            tasks.register('kspKotlin') {
                outputs.file(schema)
                doLast {
                    def file = schema.get().asFile
                    file.parentFile.mkdirs()
                    file.text = 'type Query { fromKotlin: String }\\n'
                }
            }
            """.formatted(CODE_FIRST_SCHEMA));
        write("settings.gradle", "pluginManagement { includeBuild('fake-ksp') }\nrootProject.name = 'ksp'\n");
        write("build.gradle", """
            plugins {
                id 'com.google.devtools.ksp'
                id 'io.micronaut.graphql'
            }

            graphql {
                codeFirst()
            }
            """ + GENERATOR);
        write("src/main/graphql/kotlin.graphql", "query FromKotlin { fromKotlin }");

        BuildResult result = run("--configuration-cache", "graphqlValidate");

        assertEquals(TaskOutcome.SUCCESS, result.task(":kspKotlin").getOutcome());
        assertEquals(TaskOutcome.SUCCESS, result.task(":graphqlValidate").getOutcome());
    }

    @Test
    void codeFirstDoesNotNeedTheMainKspTask() {
        // stands in for the KSP plugin of a project whose processors are only in kspTest: there is no kspKotlin task
        write("fake-ksp/settings.gradle", "rootProject.name = 'fake-ksp'\n");
        write("fake-ksp/build.gradle", "plugins { id 'groovy-gradle-plugin' }\n");
        write("fake-ksp/src/main/groovy/com.google.devtools.ksp.gradle", "tasks.register('kspTestKotlin')\n");
        write("settings.gradle", "pluginManagement { includeBuild('fake-ksp') }\nrootProject.name = 'ksp-test'\n");
        write("build.gradle", """
            plugins {
                id 'java'
                id 'com.google.devtools.ksp'
                id 'io.micronaut.graphql'
            }

            graphql {
                codeFirst()
            }

            tasks.named('compileJava') {
                def schema = destinationDirectory.file('%s')
                doLast {
                    def file = schema.get().asFile
                    file.parentFile.mkdirs()
                    file.text = 'type Query { hello: String }\\n'
                }
            }
            """.formatted(CODE_FIRST_SCHEMA) + GENERATOR);
        write("src/main/java/example/Api.java", "package example;\npublic class Api {}\n");
        write("src/main/graphql/hello.graphql", "query Hello { hello }");

        BuildResult result = run("--configuration-cache", "graphqlValidate");

        assertEquals(TaskOutcome.SUCCESS, result.task(":compileJava").getOutcome());
        assertEquals(TaskOutcome.SUCCESS, result.task(":graphqlValidate").getOutcome());
        assertTrue(read("build/reports/graphql/validation.txt").contains("1 schema file(s), 1 operation file(s), 0 problem(s)"));
    }

    @Test
    void keepsTheDefaultGeneratorWhenOnlyGraphQLJavaIsDeclared() {
        write("build.gradle", PLUGINS + """

            repositories {
                maven { url = uri('%s') }
                mavenCentral()
            }

            dependencies {
                graphqlGenerator 'com.graphql-java:graphql-java:%s'
            }
            """.formatted(System.getProperty("graphql.build.repository"), System.getProperty("graphql.java.version")));
        write("src/main/resources/graphql/schema.graphqls", SCHEMA);
        write("src/main/graphql/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id title } }");

        BuildResult result = run("graphqlValidate");

        assertEquals(TaskOutcome.SUCCESS, result.task(":graphqlValidate").getOutcome());
        assertTrue(read("build/reports/graphql/validation.txt").contains("0 problem(s)"));
    }

    @Test
    void theDocumentedSetupCompilesTheGeneratedSources() {
        // everything from repositories, as the guide shows: the JSpecify dependency is the project's
        write("build.gradle", PLUGINS + """

            repositories {
                maven { url = uri('%s') }
                mavenCentral()
            }

            dependencies {
                compileOnly 'org.jspecify:jspecify:1.0.0'
            }

            graphql {
                client {
                    serdeable = false
                }
            }
            """.formatted(System.getProperty("graphql.build.repository")));
        write("src/main/resources/graphql/schema.graphqls", SCHEMA);
        write("src/main/graphql/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id title } }");

        BuildResult result = run("compileJava");

        assertEquals(TaskOutcome.SUCCESS, result.task(":compileJava").getOutcome());
        assertTrue(read("build/generated/sources/graphql-client/graphql/client/package-info.java").contains("@NullMarked"));
        assertTrue(Files.isRegularFile(projectDir.resolve("build/classes/java/main/graphql/client/GetBookQuery.class")));
    }

    @Test
    void resolvesTheGeneratorAndKeepsGraphQLJavaOffTheBuildClassPath() {
        write("build.gradle", PLUGINS + """

            repositories {
                maven { url = uri('%s') }
                mavenCentral()
            }

            tasks.register('checkBuildClassPath') {
                def loader = io.micronaut.graphql.gradle.GraphQLGradlePlugin.classLoader
                doLast {
                    try {
                        loader.loadClass('graphql.GraphQL')
                        throw new GradleException('GraphQL Java is on the build class path')
                    } catch (ClassNotFoundException expected) {
                        println('graphql-java is not on the build class path')
                    }
                }
            }
            """.formatted(System.getProperty("graphql.build.repository")));
        write("src/main/resources/graphql/schema.graphqls", SCHEMA);
        write("src/main/graphql/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id title } }");

        BuildResult result = run("graphqlValidate", "checkBuildClassPath");

        assertEquals(TaskOutcome.SUCCESS, result.task(":graphqlValidate").getOutcome());
        assertTrue(result.getOutput().contains("graphql-java is not on the build class path"), result.getOutput());
    }

    private BuildResult run(String... args) {
        return runner(args).build();
    }

    private BuildResult runAndFail(String... args) {
        return runner(args).buildAndFail();
    }

    private GradleRunner runner(String... args) {
        if (!Files.exists(projectDir.resolve("settings.gradle"))) {
            write("settings.gradle", "rootProject.name = 'test'\n");
        }
        List<String> arguments = new ArrayList<>(List.of(args));
        arguments.add("--stacktrace");
        // the tests change files right before a build: Gradle reads them again, rather than rely on the file system
        // events of a watcher that may come after the build started
        arguments.add("--no-watch-fs");
        return GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withArguments(arguments)
            .withPluginClasspath()
            .forwardOutput();
    }

    private void write(String path, String content) {
        try {
            Path file = projectDir.resolve(path);
            Files.createDirectories(file.getParent());
            Files.writeString(file, content);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void delete(String path) {
        try {
            Files.delete(projectDir.resolve(path));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private String read(String path) {
        try {
            return Files.readString(projectDir.resolve(path));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
