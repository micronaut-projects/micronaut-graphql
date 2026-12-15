package io.micronaut.graphql.generator.client;

import io.micronaut.graphql.generator.Fixtures;
import io.micronaut.graphql.generator.GraphQLSourceException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientGeneratorTest {

    private static final String OPERATIONS = """
        query GetBook($id: ID!) {
          book(id: $id) {
            ...BookFields
            author { name }
          }
        }

        query Search($text: String!) {
          search(text: $text) {
            __typename
            ... on Book { id title }
            ... on Author { id name }
          }
          node(id: "1") { id ... on Author { name } }
        }

        mutation AddBook($input: BookInput!) {
          addBook(input: $input) { id genre published }
        }
        """;

    private static final String FRAGMENTS = """
        fragment BookFields on Book {
          id
          title
          class
          primary: author { name }
        }
        """;

    @TempDir
    Path dir;

    @Test
    void generatesCompilableRecords() throws Exception {
        ClientGenerator.Result result = generate(true, Map.of("Date", "java.time.LocalDate"));

        Path pkg = dir.resolve("out/example/client");
        assertEquals(List.of("AddBookMutation.java", "AuthorInput.java", "BookInput.java", "Genre.java", "GetBookQuery.java", "SearchQuery.java"),
            result.files().stream().map(f -> f.getFileName().toString()).toList());
        assertTrue(result.warnings().isEmpty(), result.warnings().toString());

        String getBook = Fixtures.read(pkg.resolve("GetBookQuery.java"));
        assertTrue(getBook.startsWith(ClientGenerator.GENERATED_MARKER + "\npackage example.client;\n"), getBook);
        assertTrue(getBook.contains("@Serdeable\npublic record GetBookQuery(\n    Book book\n) {"), getBook);
        assertTrue(getBook.contains("public static final String OPERATION_NAME = \"GetBook\";"), getBook);
        assertTrue(getBook.contains("public static final String DOCUMENT = \"query GetBook($id:ID!){book(id:$id){...BookFields author{name}}} fragment BookFields on Book {id title class primary:author{name}}\";"), getBook);
        assertTrue(getBook.contains("public record Variables(\n        String id\n    ) {"), getBook);
        // fragment fields flattened, alias and keyword handled
        assertTrue(getBook.contains("        String id,\n        String title,\n        @com.fasterxml.jackson.annotation.JsonProperty(\"class\") String class_,\n        Primary primary,\n        Author author\n"), getBook);
        assertTrue(getBook.contains(" * @param book Finds a book"), getBook);

        String search = Fixtures.read(pkg.resolve("SearchQuery.java"));
        assertTrue(search.contains("import java.util.List;"), search);
        assertTrue(search.contains("List<Search> search,"), search);
        assertTrue(search.contains("String __typename,\n        String id,\n        String title,\n        String name\n"), search);

        String addBook = Fixtures.read(pkg.resolve("AddBookMutation.java"));
        assertTrue(addBook.contains("Genre genre,\n        java.time.LocalDate published\n"), addBook);
        assertTrue(addBook.contains("BookInput input"), addBook);

        String genre = Fixtures.read(pkg.resolve("Genre.java"));
        assertTrue(genre.contains("public enum Genre {\n    FICTION,\n    /**\n     * Science books\n     */\n    SCIENCE,\n    HISTORY\n}"), genre);

        String bookInput = Fixtures.read(pkg.resolve("BookInput.java"));
        assertTrue(bookInput.contains("public record BookInput(\n    String title,\n    Genre genre,\n    AuthorInput author\n) {"), bookInput);

        Path classes = dir.resolve("classes");
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), classes));
        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader())) {
            Class<?> type = loader.loadClass("example.client.GetBookQuery$Book");
            assertTrue(type.isRecord());
            assertEquals(List.of("id", "title", "class_", "primary", "author"),
                Arrays.stream(type.getRecordComponents()).map(RecordComponent::getName).toList());
            assertEquals("GetBook", loader.loadClass("example.client.GetBookQuery").getField("OPERATION_NAME").get(null));
        }
    }

    @Test
    void generatesPlainRecordsWithoutSerdeable() {
        ClientGenerator.Result result = generate(false, Map.of());

        assertEquals(List.of("The scalar Date has no Java type mapping and is generated as Object"), result.warnings());
        String getBook = Fixtures.read(dir.resolve("out/example/client/GetBookQuery.java"));
        assertFalse(getBook.contains("Serdeable"), getBook);
        assertFalse(getBook.contains("JsonProperty"), getBook);
        assertTrue(Fixtures.read(dir.resolve("out/example/client/AddBookMutation.java")).contains("Object published"));
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), dir.resolve("classes")));
    }

    @Test
    void generationIsDeterministicAndRemovesStaleFiles() throws Exception {
        generate(true, Map.of());
        String first = Fixtures.read(dir.resolve("out/example/client/SearchQuery.java"));
        Path stale = Fixtures.write(dir, "out/example/client/OldQuery.java", ClientGenerator.GENERATED_MARKER + "\nclass OldQuery {}\n");
        Path handWritten = Fixtures.write(dir, "out/example/client/Helper.java", "package example.client;\nclass Helper {}\n");

        generate(true, Map.of());

        assertEquals(first, Fixtures.read(dir.resolve("out/example/client/SearchQuery.java")));
        assertFalse(Files.exists(stale));
        assertTrue(Files.exists(handWritten));
    }

    @Test
    void neverReplacesAFileItDidNotGenerate() {
        String handWritten = "package example.client;\npublic class GetBookQuery {}\n";
        Path getBook = Fixtures.write(dir, "out/example/client/GetBookQuery.java", handWritten);
        Path stale = Fixtures.write(dir, "out/example/client/OldQuery.java", ClientGenerator.GENERATED_MARKER + "\nclass OldQuery {}\n");

        GraphQLSourceException e = assertThrows(GraphQLSourceException.class, () -> generate(true, Map.of()));

        assertEquals(1, e.getProblems().size(), e.getMessage());
        assertTrue(e.getMessage().contains("out/example/client/GetBookQuery.java: The generated type GetBookQuery would replace this file"), e.getMessage());
        // nothing was written or deleted
        assertEquals(handWritten, Fixtures.read(getBook));
        assertTrue(Files.exists(stale));
        assertFalse(Files.exists(dir.resolve("out/example/client/SearchQuery.java")));
    }

    @Test
    void nestedNamesDoNotClash() {
        Fixtures.write(dir, "schema.graphqls", Fixtures.SCHEMA);
        Fixtures.write(dir, "ops/ops.graphql", """
            query Book {
              book(id: "1") {
                author { books { author { name } } }
                genre
              }
              genreBook: book(id: "2") { id }
            }
            """);

        ClientGenerator.generate(config(false, Map.of()));

        String source = Fixtures.read(dir.resolve("out/example/client/BookQuery.java"));
        assertTrue(source.contains("public record Book(\n        Author author,\n        Genre genre\n    )"), source);
        assertTrue(source.contains("public record Author2("), source);
        assertTrue(source.contains("public record GenreBook("), source);
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), dir.resolve("classes")));
    }

    @Test
    void invalidOrAnonymousOperationsFail() {
        Fixtures.write(dir, "schema.graphqls", Fixtures.SCHEMA);
        Fixtures.write(dir, "ops/ops.graphql", "{ book(id: \"1\") { id } }\nquery Bad { book(id: \"1\") { nope } }\n");

        GraphQLSourceException e = assertThrows(GraphQLSourceException.class, () -> ClientGenerator.generate(config(false, Map.of())));

        assertEquals(3, e.getProblems().size(), e.getMessage());
        assertTrue(e.getMessage().contains("ops/ops.graphql:1:1: Anonymous operation"), e.getMessage());
        assertTrue(e.getMessage().contains("ops/ops.graphql:2:"), e.getMessage());
    }

    private ClientGenerator.Result generate(boolean serdeable, Map<String, String> scalars) {
        Fixtures.write(dir, "schema.graphqls", Fixtures.SCHEMA);
        Fixtures.write(dir, "ops/operations.graphql", OPERATIONS);
        Fixtures.write(dir, "ops/fragments/book.graphql", FRAGMENTS);
        return ClientGenerator.generate(config(serdeable, scalars));
    }

    private ClientGeneratorConfig config(boolean serdeable, Map<String, String> scalars) {
        return new ClientGeneratorConfig(List.of(dir.resolve("schema.graphqls")), List.of(dir.resolve("ops")),
            dir.resolve("out"), "example.client", serdeable, scalars, dir);
    }
}
