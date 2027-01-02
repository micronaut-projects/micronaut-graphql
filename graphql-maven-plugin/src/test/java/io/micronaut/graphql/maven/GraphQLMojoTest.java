package io.micronaut.graphql.maven;

import org.apache.maven.artifact.Artifact;
import org.apache.maven.artifact.DefaultArtifact;
import org.apache.maven.artifact.handler.DefaultArtifactHandler;
import org.apache.maven.model.Build;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugin.descriptor.MojoDescriptor;
import org.apache.maven.plugin.logging.SystemStreamLog;
import org.apache.maven.project.MavenProject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the goals on real GraphQL files.
 */
class GraphQLMojoTest {

    private static final String SCHEMA = """
        type Query {
          book(id: ID!): Book
        }
        type Book {
          id: ID!
          title: String!
          genre: Genre
          published: Date
        }
        enum Genre { FICTION SCIENCE }
        scalar Date
        """;

    @TempDir
    Path dir;

    private MavenProject project;

    @BeforeEach
    void setUp() throws IOException {
        project = new MavenProject();
        project.setFile(dir.resolve("pom.xml").toFile());
        Build build = new Build();
        build.setDirectory(dir.resolve("target").toString());
        build.setOutputDirectory(dir.resolve("target/classes").toString());
        project.setBuild(build);
        write("src/main/resources/graphql/schema.graphqls", SCHEMA);
    }

    @Test
    void validatePassesAndWritesTheReport() throws Exception {
        write("src/main/graphql/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id title } }");

        validate().execute();

        String report = Files.readString(dir.resolve("target/graphql/validation.txt"));
        assertTrue(report.contains("1 schema file(s), 1 operation file(s), 0 problem(s)"), report);
    }

    @Test
    void validateFailsWithTheLocationOfEachProblem() throws Exception {
        write("src/main/graphql/book.graphql", "query GetBook {\n  book(id: 1) {\n    isbn\n  }\n}\n");

        MojoFailureException e = assertThrows(MojoFailureException.class, () -> validate().execute());

        assertTrue(e.getMessage().contains("src/main/graphql/book.graphql:3:5: Validation error (FieldUndefined@[book/isbn])"), e.getMessage());
    }

    @Test
    void validatesTheOperationsAgainstTheClientSchema() throws Exception {
        write("remote/weather.graphqls", "type Query { weather(city: String!): Float }");
        write("src/main/graphql/weather.graphql", "query Weather($city: String!) { weather(city: $city) }");
        ValidateMojo mojo = validate();
        mojo.clientSchemaFiles = List.of(dir.resolve("remote/weather.graphqls").toFile());
        Path report = dir.resolve("target/graphql/validation.txt");

        mojo.execute();
        assertTrue(Files.readString(report).contains("2 schema file(s), 1 operation file(s), 0 problem(s)"), Files.readString(report));

        // the schema of the server is still validated
        write("src/main/resources/graphql/schema.graphqls", "type Query { book: Missing }");
        assertThrows(MojoFailureException.class, mojo::execute);

        // an application without a schema of its own
        Files.delete(dir.resolve("src/main/resources/graphql/schema.graphqls"));
        mojo.execute();
        assertTrue(Files.readString(report).contains("1 schema file(s), 1 operation file(s), 0 problem(s)"), Files.readString(report));
        write("src/main/graphql/weather.graphql", "query Weather { book }");
        MojoFailureException e = assertThrows(MojoFailureException.class, mojo::execute);
        assertTrue(e.getMessage().contains("FieldUndefined@[book]"), e.getMessage());
    }

    @Test
    void aConfiguredClientSchemaThatDoesNotExistFails() throws Exception {
        write("src/main/graphql/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id title } }");
        File missing = dir.resolve("remote/wether.graphqls").toFile();
        File existing = dir.resolve("src/main/resources/graphql/schema.graphqls").toFile();

        // alone, and next to a file that has all the operation needs
        for (List<File> files : List.of(List.of(missing), List.of(existing, missing))) {
            ValidateMojo validate = validate();
            validate.clientSchemaFiles = files;
            GenerateClientMojo generate = generateClient();
            generate.clientSchemaFiles = files;
            for (AbstractGraphQLMojo mojo : List.of(validate, generate)) {
                MojoFailureException e = assertThrows(MojoFailureException.class, mojo::execute);
                assertTrue(e.getMessage().contains("No GraphQL schema files found in [" + missing + "]"), e.getMessage());
            }
        }
    }

    @Test
    void generatesTheClientFromTheClientSchema() throws Exception {
        write("remote/weather.graphqls", "type Query { weather(city: String!): Float }");
        write("src/main/graphql/weather.graphql", "query Weather($city: String!) { weather(city: $city) }");
        GenerateClientMojo mojo = generateClient();
        mojo.clientSchemaFiles = List.of(dir.resolve("remote").toFile());

        mojo.execute();

        assertTrue(Files.exists(dir.resolve("target/generated-sources/graphql/example/client/WeatherQuery.java")));
    }

    @Test
    void validateRemovesTheReportOfAPreviousRunWhenTheSchemaIsRemoved() throws Exception {
        ValidateMojo mojo = validate();
        mojo.execute();
        assertTrue(Files.readString(dir.resolve("target/graphql/validation.txt")).contains("1 schema file(s)"));

        // the next run, without clean
        Files.delete(dir.resolve("src/main/resources/graphql/schema.graphqls"));
        validate().execute();

        assertFalse(Files.exists(dir.resolve("target/graphql/validation.txt")), "the counts of the previous run");
    }

    @Test
    void namedValidateExecutionsWriteReportsOfTheirOwn() throws Exception {
        write("src/admin/graphql/.keep", "");
        ValidateMojo api = validateExecution("api", "src/main/resources/graphql");
        ValidateMojo admin = validateExecution("admin", "src/admin/graphql");

        api.execute();
        // without schema files, the admin execution skips, and deletes its own report
        admin.execute();

        assertTrue(Files.readString(api.getReportFile().toPath()).contains("1 schema file(s)"));
        assertFalse(Files.exists(admin.getReportFile().toPath()));
        assertNotEquals(api.getReportFile(), admin.getReportFile());
        assertEquals(dir.resolve("target/graphql").toFile(), api.getReportFile().getParentFile());
        // the ids Maven gives the goal keep the documented report: the execution without an id, of the command line
        // and of a packaging
        for (String id : List.of("default", "default-cli", "default-validate")) {
            ValidateMojo unnamed = validateExecution(id, "src/main/resources/graphql");
            unnamed.execute();
            assertEquals(dir.resolve("target/graphql/validation.txt").toFile(), unnamed.getReportFile(), id);
        }
        assertTrue(Files.exists(api.getReportFile().toPath()));

        // named executions whose ids only start like those of Maven
        ValidateMojo defaultApi = validateExecution("default-api", "src/main/resources/graphql");
        ValidateMojo defaultAdmin = validateExecution("default-admin", "src/admin/graphql");
        defaultApi.execute();
        defaultAdmin.execute();
        assertTrue(Files.readString(defaultApi.getReportFile().toPath()).contains("1 schema file(s)"));
        assertNotEquals(defaultApi.getReportFile(), defaultAdmin.getReportFile());
        assertNotEquals(dir.resolve("target/graphql/validation.txt").toFile(), defaultApi.getReportFile());
    }

    private ValidateMojo validateExecution(String id, String schemaDirectory) {
        ValidateMojo mojo = new ValidateMojo();
        configure(mojo);
        mojo.schemaDirectory = dir.resolve(schemaDirectory).toFile();
        mojo.operationsDirectory = dir.resolve("src/main/graphql").toFile();
        mojo.mojoExecution = new MojoExecution(new MojoDescriptor(), id);
        return mojo;
    }

    @Test
    void validateReadsTheGeneratedSchemaInCodeFirstMode() throws Exception {
        Files.delete(dir.resolve("src/main/resources/graphql/schema.graphqls"));
        ValidateMojo mojo = validate();
        mojo.codeFirst = true;
        List<String> warnings = new ArrayList<>();
        mojo.setLog(new SystemStreamLog() {
            @Override
            public void warn(CharSequence content) {
                warnings.add(content.toString());
            }
        });
        mojo.execute();
        assertFalse(Files.exists(dir.resolve("target/graphql/validation.txt")), "skipped without schema");
        assertEquals(List.of("No generated GraphQL schema matches META-INF/micronaut/graphql/generated/*/schema.graphqls in "
            + dir.resolve("target/classes") + ", skipping the validation"), warnings);

        write("target/classes/META-INF/micronaut/graphql/generated/0123456789abcdef/schema.graphqls", "type Query { hello: String }");
        write("src/main/graphql/hello.graphql", "query Hello { hello }");
        mojo.execute();
        assertTrue(Files.readString(dir.resolve("target/graphql/validation.txt")).contains("1 schema file(s), 1 operation file(s), 0 problem(s)"));

        // with a module id, only the schema of that module is read
        write("target/classes/META-INF/micronaut/graphql/generated/books_api_48f15ec5/schema.graphqls", "type Query { books: [String] }");
        write("src/main/graphql/hello.graphql", "query Books { books }");
        mojo.moduleId = "books-api";
        mojo.execute();
        assertTrue(Files.readString(dir.resolve("target/graphql/validation.txt")).contains("1 schema file(s), 1 operation file(s), 0 problem(s)"));
        assertEquals(1, warnings.size(), "a schema was found");
    }

    @ParameterizedTest
    @ValueSource(strings = {"books", "Books2", "books-api", "books.api", "books_api", "b\u00fccher"})
    void aModuleIdNamesTheDirectoryThatTheProcessorWrites(String moduleId) throws Exception {
        // the class that names it is internal to the processor
        Method id = Class.forName("io.micronaut.graphql.processor.ModuleWriter").getDeclaredMethod("id", String.class);
        id.setAccessible(true);
        ValidateMojo mojo = validate();
        mojo.moduleId = moduleId;

        assertEquals("META-INF/micronaut/graphql/generated/" + id.invoke(null, moduleId) + "/schema.graphqls", mojo.getGeneratedSchemaPath());
    }

    @Test
    void diffAndUpdateBaseline() throws Exception {
        DiffMojo diff = new DiffMojo();
        configure(diff);
        diff.baselineFile = dir.resolve("graphql/schema-baseline.graphqls").toFile();
        diff.reportDirectory = dir.resolve("target/graphql/diff").toFile();
        diff.execute();
        assertFalse(Files.exists(diff.reportDirectory.toPath()), "skipped without baseline");

        UpdateBaselineMojo update = new UpdateBaselineMojo();
        configure(update);
        update.baselineFile = diff.baselineFile;
        update.execute();
        assertTrue(Files.readString(diff.baselineFile.toPath()).contains("type Book {"));

        diff.execute();
        assertTrue(Files.readString(dir.resolve("target/graphql/diff/schema-diff.txt")).contains("0 breaking"));

        write("src/main/resources/graphql/schema.graphqls", SCHEMA.replace("  published: Date\n", ""));
        MojoFailureException e = assertThrows(MojoFailureException.class, diff::execute);
        assertTrue(e.getMessage().contains("[MISSING] Book.published"), e.getMessage());
        assertTrue(Files.readString(dir.resolve("target/graphql/diff/schema-diff.json")).contains("\"breaking\": 1"));

        diff.allowBreakingChanges = true;
        diff.execute();

        update.execute();
        diff.allowBreakingChanges = false;
        diff.execute();
    }

    @Test
    void diffReportsTheRemovalOfTheWholeSchema() throws Exception {
        DiffMojo diff = new DiffMojo();
        configure(diff);
        diff.baselineFile = dir.resolve("graphql/schema-baseline.graphqls").toFile();
        diff.reportDirectory = dir.resolve("target/graphql/diff").toFile();
        UpdateBaselineMojo update = new UpdateBaselineMojo();
        configure(update);
        update.baselineFile = diff.baselineFile;
        update.execute();

        Files.delete(dir.resolve("src/main/resources/graphql/schema.graphqls"));
        MojoFailureException e = assertThrows(MojoFailureException.class, diff::execute);

        assertTrue(e.getMessage().contains("[MISSING] Query: The new API has no schema files, so it is missing the type 'Query'"), e.getMessage());
        assertTrue(e.getMessage().contains("If the API was removed on purpose, delete the baseline graphql/schema-baseline.graphqls."), e.getMessage());
        assertTrue(Files.readString(dir.resolve("target/graphql/diff/schema-diff.json")).contains("\"breaking\": 4"));
    }

    @Test
    void removingTheLastOperationRemovesTheGeneratedSources() throws Exception {
        GenerateClientMojo mojo = new GenerateClientMojo();
        configure(mojo);
        mojo.operationsDirectory = dir.resolve("src/main/graphql").toFile();
        mojo.outputDirectory = dir.resolve("target/generated-sources/graphql").toFile();
        mojo.packageName = "example.client";
        write("src/main/graphql/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id genre } }");
        write("target/generated-sources/graphql/example/client/Helper.java", "package example.client;\nclass Helper {}\n");
        mojo.execute();
        Path generated = dir.resolve("target/generated-sources/graphql/example/client/GetBookQuery.java");
        assertTrue(Files.isRegularFile(generated));

        Files.delete(dir.resolve("src/main/graphql/book.graphql"));
        mojo.execute();

        assertFalse(Files.exists(generated));
        assertFalse(Files.exists(dir.resolve("target/generated-sources/graphql/example/client/Genre.java")));
        assertTrue(Files.exists(dir.resolve("target/generated-sources/graphql/example/client/Helper.java")), "not generated, kept");
    }

    @Test
    void executionsThatShareTheOutputDirectoryDeleteOnlyTheirOwnSources() throws Exception {
        GenerateClientMojo books = clientExecution("books", "src/main/graphql/books", "example.books");
        GenerateClientMojo authors = clientExecution("authors", "src/main/graphql/authors", "example.authors");
        write("src/main/graphql/books/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id genre } }");
        write("src/main/graphql/authors/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id title } }");
        books.execute();
        authors.execute();
        Path book = dir.resolve("target/generated-sources/graphql/example/books/GetBookQuery.java");
        Path genre = dir.resolve("target/generated-sources/graphql/example/books/Genre.java");
        Path author = dir.resolve("target/generated-sources/graphql/example/authors/GetBookQuery.java");
        assertTrue(Files.isRegularFile(book));
        assertTrue(Files.isRegularFile(genre));
        assertTrue(Files.isRegularFile(author));

        // the second execution has no operations left: the first one's client is still compiled
        Files.delete(dir.resolve("src/main/graphql/authors/book.graphql"));
        books.execute();
        authors.execute();
        assertTrue(Files.isRegularFile(book));
        assertTrue(Files.isRegularFile(genre));
        assertFalse(Files.exists(author));

        // an execution that moves to another package deletes what it generated in the old one, only
        books.packageName = "example.library";
        write("src/main/graphql/authors/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id title } }");
        authors.execute();
        books.execute();
        assertFalse(Files.exists(book));
        assertFalse(Files.exists(genre));
        assertTrue(Files.isRegularFile(dir.resolve("target/generated-sources/graphql/example/library/GetBookQuery.java")));
        assertTrue(Files.isRegularFile(author));
    }

    @Test
    void anExecutionKeepsTheSourcesOfAPackageAnotherExecutionTookOver() throws Exception {
        GenerateClientMojo books = clientExecution("books", "src/main/graphql/books", "example.books");
        GenerateClientMojo authors = clientExecution("authors", "src/main/graphql/authors", "example.authors");
        write("src/main/graphql/books/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id genre } }");
        write("src/main/graphql/authors/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id title } }");
        books.execute();
        authors.execute();
        Path book = dir.resolve("target/generated-sources/graphql/example/books/GetBookQuery.java");
        Path genre = dir.resolve("target/generated-sources/graphql/example/books/Genre.java");
        assertTrue(Files.readString(book).contains("genre"));

        // the next build: authors takes over example.books and runs first, books moves to example.library
        authors.packageName = "example.books";
        books.packageName = "example.library";
        authors.execute();
        books.execute();
        assertTrue(Files.isRegularFile(book), "generated by authors in this build");
        assertTrue(Files.readString(book).contains("title"));
        assertFalse(Files.exists(genre), "generated by books before, by no execution now");
        assertTrue(Files.isRegularFile(dir.resolve("target/generated-sources/graphql/example/library/GetBookQuery.java")));
        assertFalse(Files.exists(dir.resolve("target/generated-sources/graphql/example/authors/GetBookQuery.java")));
    }

    @Test
    void executionIdsThatDifferInCaseListTheirSourcesInDistinctFiles() {
        String books = GenerateClientMojo.generatedListName("books");
        String upper = GenerateClientMojo.generatedListName("Books");
        String unsafe = GenerateClientMojo.generatedListName("books/");
        String sanitized = GenerateClientMojo.generatedListName("books_");
        assertEquals(4, Stream.of(books, upper, unsafe, sanitized).map(name -> name.toLowerCase(Locale.ROOT)).distinct().count());
        assertTrue(books.startsWith(".micronaut-graphql-client-books-") && books.endsWith(".files"), books);
    }

    private GenerateClientMojo clientExecution(String id, String operations, String packageName) {
        GenerateClientMojo mojo = new GenerateClientMojo();
        configure(mojo);
        mojo.operationsDirectory = dir.resolve(operations).toFile();
        mojo.outputDirectory = dir.resolve("target/generated-sources/graphql").toFile();
        mojo.packageName = packageName;
        mojo.mojoExecution = new MojoExecution(new MojoDescriptor(), id);
        return mojo;
    }

    @Test
    void generateClientAddsTheCompileSourceRoot() throws Exception {
        GenerateClientMojo mojo = generateClient();
        mojo.scalars = Map.of("Date", "java.time.LocalDate");
        mojo.execute();
        assertTrue(project.getCompileSourceRoots().isEmpty(), "skipped without operations");

        write("src/main/graphql/book.graphql", "query GetBook($id: ID!) { book(id: $id) { id genre published } }");
        mojo.execute();

        assertEquals(List.of(mojo.outputDirectory.getAbsolutePath()), project.getCompileSourceRoots());
        String source = Files.readString(dir.resolve("target/generated-sources/graphql/example/client/GetBookQuery.java"));
        assertTrue(source.contains("@Nullable LocalDate published"), source);
        assertTrue(Files.exists(dir.resolve("target/generated-sources/graphql/example/client/package-info.java")));
        assertTrue(Files.exists(dir.resolve("target/generated-sources/graphql/example/client/Genre.java")));

        mojo.nullability = "NONE";
        mojo.execute();
        assertFalse(Files.exists(dir.resolve("target/generated-sources/graphql/example/client/package-info.java")));

        mojo.scalars = Map.of();
        mojo.failOnUnmappedScalars = true;
        assertThrows(MojoFailureException.class, mojo::execute);

        mojo.failOnUnmappedScalars = false;
        write("src/main/graphql/book.graphql", "query GetBook { book(id: 1) { nope } }");
        assertThrows(MojoFailureException.class, mojo::execute);
    }

    @Test
    void generateClientReadsTheScalarsOfTheDependenciesAndNotThoseOfTheLastBuild() throws Exception {
        write("target/classes/META-INF/micronaut/graphql/scalars.properties", "java.time.LocalDate=Date\n");
        write("src/main/graphql/book.graphql", "query GetBook($id: ID!) { book(id: $id) { published } }");
        GenerateClientMojo mojo = generateClient();
        mojo.failOnUnmappedScalars = true;

        assertThrows(MojoFailureException.class, mojo::execute);

        write("types/META-INF/micronaut/graphql/scalars.properties", "java.time.Instant=Date\n");
        DefaultArtifactHandler handler = new DefaultArtifactHandler("jar");
        handler.setAddedToClasspath(true);
        Artifact types = new DefaultArtifact("example", "types", "1.0", Artifact.SCOPE_COMPILE, "jar", null, handler);
        types.setFile(dir.resolve("types").toFile());
        project.setArtifacts(Set.of(types));
        mojo.execute();

        String source = Files.readString(dir.resolve("target/generated-sources/graphql/example/client/GetBookQuery.java"));
        assertTrue(source.contains("@Nullable Instant published"), source);
    }

    @Test
    void skip() throws Exception {
        write("src/main/graphql/book.graphql", "query GetBook { book(id: 1) { nope } }");
        ValidateMojo mojo = validate();
        mojo.skip = true;
        mojo.execute();
        assertFalse(Files.exists(dir.resolve("target/graphql/validation.txt")));
    }

    private ValidateMojo validate() {
        ValidateMojo mojo = new ValidateMojo();
        configure(mojo);
        mojo.operationsDirectory = dir.resolve("src/main/graphql").toFile();
        mojo.reportFile = dir.resolve("target/graphql/validation.txt").toFile();
        return mojo;
    }

    private GenerateClientMojo generateClient() {
        GenerateClientMojo mojo = new GenerateClientMojo();
        configure(mojo);
        mojo.operationsDirectory = dir.resolve("src/main/graphql").toFile();
        mojo.outputDirectory = dir.resolve("target/generated-sources/graphql").toFile();
        mojo.packageName = "example.client";
        return mojo;
    }

    private void configure(AbstractGraphQLMojo mojo) {
        mojo.project = project;
        mojo.schemaDirectory = dir.resolve("src/main/resources/graphql").toFile();
    }

    private void write(String path, String content) throws IOException {
        Path file = dir.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
