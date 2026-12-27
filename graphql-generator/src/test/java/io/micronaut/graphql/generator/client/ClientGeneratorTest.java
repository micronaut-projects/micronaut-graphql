package io.micronaut.graphql.generator.client;

import io.micronaut.graphql.generator.Fixtures;
import io.micronaut.graphql.generator.GraphQLSourceException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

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
    void eachSchemaSourceNeedsAnSdlFile() {
        Path schema = Fixtures.write(dir, "api/schema.graphqls", "type Query { hello: String }");
        Path operations = Fixtures.write(dir, "ops/hello.graphql", "query Hello { hello }");
        Path mistyped = dir.resolve("api/typs.graphqls");

        GraphQLSourceException e = assertThrows(GraphQLSourceException.class, () -> ClientGenerator.generate(new ClientGeneratorConfig(
            List.of(schema, mistyped), List.of(operations), dir.resolve("out"), "example.client", false, Map.of(), dir,
            NullabilityMode.JSPECIFY, false, ClientGeneratorConfig.DEFAULT_STYLE)));

        assertTrue(e.getMessage().contains("No GraphQL schema files found in [" + mistyped + "]"), e.getMessage());
        assertFalse(Files.exists(dir.resolve("out")));
    }

    @Test
    void generatesCompilableRecords() throws Exception {
        ClientGenerator.Result result = generate(true, Map.of("Date", "java.time.LocalDate"));

        Path pkg = dir.resolve("out/example/client");
        assertEquals(List.of("AddBookMutation.java", "AuthorInput.java", "BookInput.java", "Genre.java",
                "GetBookQuery.java", "SearchQuery.java", "package-info.java"),
            result.files().stream().map(f -> f.getFileName().toString()).toList());
        assertTrue(result.warnings().isEmpty(), result.warnings().toString());

        String packageInfo = Fixtures.read(pkg.resolve("package-info.java"));
        assertEquals(ClientGenerator.GENERATED_MARKER + "\n@NullMarked\npackage example.client;\n\nimport org.jspecify.annotations.NullMarked;\n", packageInfo);

        String getBook = Fixtures.read(pkg.resolve("GetBookQuery.java"));
        assertTrue(getBook.startsWith(ClientGenerator.GENERATED_MARKER + "\npackage example.client;\n"), getBook);
        assertTrue(getBook.contains("@Serdeable\npublic record GetBookQuery(\n    GetBookQuery. @Nullable Book book\n) {"), getBook);
        assertTrue(getBook.contains("public static final String OPERATION_NAME = \"GetBook\";"), getBook);
        assertTrue(getBook.contains("public static final String DOCUMENT = \"query GetBook($id:ID!){book(id:$id){...BookFields author{name}}} fragment BookFields on Book {id title class primary:author{name}}\";"), getBook);
        assertTrue(getBook.contains("public record Variables(\n      String id\n  ) {"), getBook);
        // fragment fields flattened, alias and keyword handled
        assertTrue(getBook.contains("@JsonProperty(\"class\")"), getBook);
        assertTrue(getBook.contains("@Nullable String class_,"), getBook);
        assertTrue(getBook.contains("String id,\n      String title,"), getBook);
        assertTrue(getBook.contains("Book.Primary primary,\n      Book.Author author"), getBook);
        assertTrue(getBook.contains(" * @param book Finds a book"), getBook);

        String search = Fixtures.read(pkg.resolve("SearchQuery.java"));
        assertTrue(search.contains("import java.util.List;"), search);
        assertTrue(search.contains("List<SearchQuery.Search> search,"), search);
        assertTrue(search.contains("String __typename,\n      @Nullable String id,\n      @Nullable String title,\n      @Nullable String name"), search);

        String addBook = Fixtures.read(pkg.resolve("AddBookMutation.java"));
        assertTrue(addBook.contains("@Nullable Genre genre,\n      @Nullable LocalDate published"), addBook);
        assertTrue(addBook.contains("BookInput input"), addBook);

        String genre = Fixtures.read(pkg.resolve("Genre.java"));
        assertTrue(genre.contains("public enum Genre {\n\n  FICTION,\n  /**\n   * Science books\n   */\n  SCIENCE,\n  HISTORY\n}"), genre);

        String bookInput = Fixtures.read(pkg.resolve("BookInput.java"));
        assertTrue(bookInput.contains("public record BookInput(\n    String title,\n    @Nullable Genre genre,\n    @Nullable AuthorInput author\n) {"), bookInput);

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
        assertTrue(getBook.contains("JsonProperty"), getBook);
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
    void cleanDeletesOnlyTheGeneratedFiles() {
        generate(true, Map.of());
        Path handWritten = Fixtures.write(dir, "out/example/client/Helper.java", "package example.client;\nclass Helper {}\n");

        List<Path> deleted = ClientGenerator.clean(dir.resolve("out"));

        assertEquals(7, deleted.size(), deleted.toString());
        assertFalse(Files.exists(dir.resolve("out/example/client/GetBookQuery.java")));
        assertTrue(Files.exists(handWritten));
        assertEquals(List.of(), ClientGenerator.clean(dir.resolve("missing")));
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
        assertTrue(source.contains("public record Book(\n      Book.Author author,\n      @Nullable Genre genre\n  )"), source);
        assertTrue(source.contains("public record Author2("), source);
        assertTrue(source.contains("public record GenreBook("), source);
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), dir.resolve("classes")));
    }

    @Test
    void keywordsAndRestrictedIdentifiersGetDistinctJavaNames() throws Exception {
        Fixtures.write(dir, "schema.graphqls", """
            type Query {
              find(a: class, b: class_, c: record, d: var, e: Kind): Result
            }
            type Result { yield: String, record: String, var: String, permits: Kind, sealed: var }
            input class { value: String }
            input class_ { other: Int }
            input record { nested: class, sealed: Boolean }
            enum var { yield record class class_ }
            enum Kind { sealed permits }
            """);
        Fixtures.write(dir, "ops/ops.graphql", """
            query Find($a: class, $b: class_, $c: record, $d: var, $e: Kind) {
              find(a: $a, b: $b, c: $c, d: $d, e: $e) { yield record var permits sealed }
            }
            """);

        ClientGenerator.Result result = ClientGenerator.generate(config(true, Map.of()));

        assertEquals(List.of("FindQuery.java", "Kind.java", "class_.java", "class__.java", "package-info.java", "record_.java", "var_.java"),
            result.files().stream().map(f -> f.getFileName().toString()).toList());
        String var = Fixtures.read(dir.resolve("out/example/client/var_.java"));
        assertTrue(var.contains("public enum var_ {"), var);
        assertTrue(var.contains("  yield,\n  record,\n  @com.fasterxml.jackson.annotation.JsonProperty(\"class\")\n  class__,\n  class_\n"), var);
        Path classes = dir.resolve("classes");
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), classes));
        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader())) {
            Class<?> variables = loader.loadClass("example.client.FindQuery$Variables");
            assertEquals(List.of("example.client.class__", "example.client.class_", "example.client.record_", "example.client.var_", "example.client.Kind"),
                Arrays.stream(variables.getRecordComponents()).map(c -> c.getType().getName()).toList());
            assertEquals(List.of("value"), componentNames(loader.loadClass("example.client.class__")));
            assertEquals(List.of("other"), componentNames(loader.loadClass("example.client.class_")));
            assertEquals(List.of("yield", "record", "var", "permits", "sealed"), componentNames(loader.loadClass("example.client.FindQuery$Find")));
        }
    }

    @Test
    void typesNamedLikeTheFirstIdentifierOfAQualifiedNameGetOtherJavaNames() throws Exception {
        Fixtures.write(dir, "schema.graphqls", """
            type Query {
              item(kind: java, origin: example): Item
            }
            type Item {
              count: Int
              kind: java
              level: Integer
              source: io
              vendor: com
              origin: example
              published: Date
            }
            enum java { JDK }
            enum Integer { ONE }
            enum io { STREAM }
            enum com { VENDOR }
            enum example { SAMPLE }
            scalar Date
            """);
        Fixtures.write(dir, "ops/ops.graphql", """
            query GetItem($kind: java, $origin: example) {
              item(kind: $kind, origin: $origin) { count kind level source vendor origin published }
            }
            """);

        ClientGenerator.Result result = ClientGenerator.generate(config(true, Map.of("Date", "java.time.LocalDate")));

        assertEquals(List.of("GetItemQuery.java", "Integer.java", "com_.java", "example_.java", "io_.java", "java_.java", "package-info.java"),
            result.files().stream().map(f -> f.getFileName().toString()).toList());
        Path classes = dir.resolve("classes");
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), classes));
        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader())) {
            Class<?> item = loader.loadClass("example.client.GetItemQuery$Item");
            assertEquals(List.of("java.lang.Integer", "example.client.java_", "example.client.Integer", "example.client.io_",
                    "example.client.com_", "example.client.example_", "java.time.LocalDate"),
                Arrays.stream(item.getRecordComponents()).map(c -> c.getType().getName()).toList());
            assertTrue(item.isAnnotationPresent(io.micronaut.serde.annotation.Serdeable.class));
        }
    }

    @Test
    void aRecordWithMoreComponentsThanAConstructorCanTakeFails() throws Exception {
        writeWideSelection(255);

        GraphQLSourceException e = assertThrows(GraphQLSourceException.class, () -> ClientGenerator.generate(config(false, Map.of())));

        assertEquals(1, e.getProblems().size(), e.getMessage());
        assertTrue(e.getMessage().contains("The record WideQuery.Wide would need 255 constructor parameter slots for its 255 components"),
            e.getMessage());
        assertTrue(e.getMessage().contains("select fewer fields in this selection set"), e.getMessage());
        assertFalse(Files.exists(dir.resolve("out")), "nothing was written");
    }

    @Test
    void oversizedVariablesAndInputObjectsGetTheirOwnAdvice() throws Exception {
        StringBuilder input = new StringBuilder("input Wide {\n");
        for (int i = 1; i <= 255; i++) {
            input.append("  f").append(i).append(": String\n");
        }
        Fixtures.write(dir, "schema.graphqls", "type Query {\n  find(filter: Wide): String\n  count(n: Long!): Int\n}\nscalar Long\n"
            + input.append("}\n"));
        // 128 long variables take 256 slots, while the 128 Integer fields that use them take 128
        StringBuilder variables = new StringBuilder();
        StringBuilder fields = new StringBuilder();
        for (int i = 1; i <= 128; i++) {
            variables.append(i == 1 ? "" : ", ").append("$n").append(i).append(": Long!");
            fields.append(" c").append(i).append(": count(n: $n").append(i).append(")");
        }
        Fixtures.write(dir, "ops/ops.graphql", "query Find($filter: Wide) { find(filter: $filter) }\n"
            + "query Count(" + variables + ") {" + fields + " }\n");

        GraphQLSourceException e = assertThrows(GraphQLSourceException.class,
            () -> ClientGenerator.generate(config(false, Map.of("Long", "long"))));

        assertEquals(2, e.getProblems().size(), e.getMessage());
        assertTrue(e.getMessage().contains("The record CountQuery.Variables would need 256 constructor parameter slots for its 128"
            + " components"), e.getMessage());
        assertTrue(e.getMessage().contains("declare fewer variables in the operation"), e.getMessage());
        assertTrue(e.getMessage().contains("The record Wide would need 255 constructor parameter slots"), e.getMessage());
        assertTrue(e.getMessage().contains("so Wide needs fewer fields in the schema"), e.getMessage());
    }

    @Test
    void conditionalSelectionsOfAScalarMappedToAPrimitiveHoldItsWrapper() throws Exception {
        Fixtures.write(dir, "schema.graphqls", """
            type Query {
              search: [Result!]!
              book: Book
            }
            union Result = Book | Author
            type Book {
              pages: Long!
              words: Long!
              chapters: Long!
            }
            type Author {
              name: String
            }
            scalar Long
            """);
        // pages is absent from an author, chapters from a response without it: only words is always there
        Fixtures.write(dir, "ops/ops.graphql", """
            query Search($all: Boolean!) {
              search { ... on Book { pages } ... on Author { name } }
              book { ... on Book { words } chapters @include(if: $all) }
            }
            """);

        ClientGenerator.generate(config(false, Map.of("Long", "long")));

        Path classes = dir.resolve("classes");
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), classes));
        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader())) {
            Class<?> search = loader.loadClass("example.client.SearchQuery$Search");
            assertEquals(List.of("java.lang.Long", "java.lang.String"),
                Arrays.stream(search.getRecordComponents()).map(c -> c.getType().getName()).toList());
            // both members of the union fit the record
            assertEquals(List.of(), Arrays.stream(search.getRecordComponents()).filter(c -> c.getType().isPrimitive()).toList());
            search.getDeclaredConstructors()[0].newInstance(null, "Herbert");
            search.getDeclaredConstructors()[0].newInstance(412L, null);
            Class<?> book = loader.loadClass("example.client.SearchQuery$Book");
            assertEquals(List.of("long", "java.lang.Long"),
                Arrays.stream(book.getRecordComponents()).map(c -> c.getType().getName()).toList());
        }
    }

    @Test
    void mergedConditionalSelectionsNoOpDirectivesAndInheritedInterfaces() throws Exception {
        Fixtures.write(dir, "schema.graphqls", """
            type Query {
              book: Book
              node: BookNode
              other: Book
              split: Book
            }
            type Book {
              id: Long!
              pages: Long!
              words: Long!
              chapters: Long!
              author: Author!
            }
            type Author {
              id: Long!
              age: Long!
            }
            interface Node {
              id: Long!
            }
            interface BookNode implements Node {
              id: Long!
            }
            type Novel implements BookNode & Node {
              id: Long!
            }
            scalar Long
            """);
        // pages only comes with the second selection of book; the literal directives always select their field;
        // every BookNode is a Node; every selection of other has its id, whichever of them selects the book
        Fixtures.write(dir, "ops/ops.graphql", """
            query Merge($details: Boolean!, $a: Boolean!, $b: Boolean!) {
              book { id words @include(if: true) chapters @skip(if: false) author { id } }
              book @include(if: $details) { pages author { age } }
              node { ... on Node { id } }
              other @include(if: $a) { id pages }
              other @include(if: $b) { id }
              split { id }
              split @include(if: $details) { author { id } author { age } }
            }
            """);

        ClientGenerator.generate(config(false, Map.of("Long", "long")));

        Path classes = dir.resolve("classes");
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), classes));
        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader())) {
            Class<?> book = loader.loadClass("example.client.MergeQuery$Book");
            assertEquals(List.of("long", "long", "long", "example.client.MergeQuery$Book$Author", "java.lang.Long"),
                Arrays.stream(book.getRecordComponents()).map(c -> c.getType().getName()).toList());
            // a false $details: the book has its id, without pages, and its author has an id without age
            Class<?> author = loader.loadClass("example.client.MergeQuery$Book$Author");
            assertEquals(List.of("long", "java.lang.Long"),
                Arrays.stream(author.getRecordComponents()).map(c -> c.getType().getName()).toList());
            book.getDeclaredConstructors()[0].newInstance(1L, 2L, 3L, author.getDeclaredConstructors()[0].newInstance(4L, null), null);
            Class<?> node = loader.loadClass("example.client.MergeQuery$Node");
            assertEquals(List.of("long"), Arrays.stream(node.getRecordComponents()).map(c -> c.getType().getName()).toList());
            // the two selections of the author of split have the same condition: an author has both fields
            Class<?> splitAuthor = loader.loadClass("example.client.MergeQuery$Split$Author");
            assertEquals(List.of("long", "long"),
                Arrays.stream(splitAuthor.getRecordComponents()).map(c -> c.getType().getName()).toList());
            Class<?> other = loader.loadClass("example.client.MergeQuery$Other");
            assertEquals(List.of("long", "java.lang.Long"),
                Arrays.stream(other.getRecordComponents()).map(c -> c.getType().getName()).toList());
        }
    }

    @Test
    void aTypeConditionIsTheTestOfTheObjectItIsOn() throws Exception {
        Fixtures.write(dir, "schema.graphqls", """
            type Query {
              node: Node
            }
            interface Node {
              next: Node
              item: Item
            }
            type A implements Node {
              next: Node
              item: Item
            }
            type B implements Node {
              next: Node
              item: Item
            }
            type Item {
              id: Long!
              age: Long!
            }
            scalar Long
            """);
        // the same ... on A tests the node for the age of node.next.item, and node.next for its id: a B node with an
        // A next has an item with its id alone, an A node with a B next an item with its age alone
        Fixtures.write(dir, "ops/ops.graphql", """
            query Chain { node { ...F next { ...F } } }
            fragment F on Node { ... on A { item { id } next { item { age } } } }
            """);

        ClientGenerator.generate(config(false, Map.of("Long", "long")));

        Path classes = dir.resolve("classes");
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), classes));
        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader())) {
            Class<?> item = loader.loadClass("example.client.ChainQuery$Node$Next$Item");
            assertEquals(List.of("java.lang.Long", "java.lang.Long"),
                Arrays.stream(item.getRecordComponents()).map(c -> c.getType().getName()).toList());
            item.getDeclaredConstructors()[0].newInstance(null, 30L);
        }
    }

    @Test
    void aDocumentLongerThanAClassFileLiteralCompiles() throws Exception {
        Fixtures.write(dir, "schema.graphqls", """
            type Query {
              echo(text: String): String
            }
            """);
        // 170,000 characters of two bytes each in the modified UTF-8 of a class file, which holds at most 65,535 in
        // a string literal; the components named String and java hide the type and the package in the record
        String text = "\u00e9".repeat(170_000);
        Fixtures.write(dir, "ops/ops.graphql", "query Echo { String: echo(text: \"" + text + "\") java: echo }\n");

        ClientGenerator.generate(config(false, Map.of()));

        Path classes = dir.resolve("classes");
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), classes));
        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader())) {
            Object document = loader.loadClass("example.client.EchoQuery").getField("DOCUMENT").get(null);
            assertEquals("query Echo{String:echo(text:\"" + text + "\") java:echo}", document);
        }
        // the chunks are joined in a balanced tree, each copied by the concat calls above it: a chain would copy the
        // joined chunks again for each one
        String source = Files.readString(dir.resolve("out/example/client/EchoQuery.java"));
        String initializer = source.substring(source.indexOf("DOCUMENT = ") + "DOCUMENT = ".length());
        int[] position = {0};
        int[] chunks = {0};
        int depth = concatDepth(initializer, position, chunks);
        assertEquals(";", initializer.substring(position[0], position[0] + 1));
        assertEquals(8, chunks[0]);
        assertEquals(3, depth, "the most concat calls above a chunk, one for each level of the tree");
    }

    /**
     * Reads a literal followed by concat calls, {@code "a".concat("b".concat("c")).concat("d")}.
     *
     * @return the most concat calls above one of its literals
     */
    private static int concatDepth(String expression, int[] position, int[] chunks) {
        assertEquals('"', expression.charAt(position[0]));
        for (position[0]++; expression.charAt(position[0]) != '"'; position[0]++) {
            if (expression.charAt(position[0]) == '\\') {
                position[0]++;
            }
        }
        position[0]++;
        chunks[0]++;
        // the receiver of each call is under the calls after it, and so is the argument of each but the first
        List<Integer> depths = new ArrayList<>(List.of(0));
        while (expression.startsWith(".concat(", position[0])) {
            position[0] += ".concat(".length();
            depths.add(concatDepth(expression, position, chunks));
            assertEquals(')', expression.charAt(position[0]));
            position[0]++;
        }
        int calls = depths.size() - 1;
        int depth = depths.get(0) + calls;
        for (int i = 1; i < depths.size(); i++) {
            depth = Math.max(depth, depths.get(i) + calls - i + 1);
        }
        return depth;
    }

    @Test
    void listsOfAScalarMappedToAPrimitiveHoldItsWrapper() throws Exception {
        Fixtures.write(dir, "schema.graphqls", """
            type Query {
              ids(after: [Long!]): [Long!]!
              total(min: Long!): Long!
              count(max: Long): Long
              item: Item
            }
            type Item {
              id: ID!
            }
            scalar Long
            """);
        // the selection aliased Long generates a nested record Long, which must not be the type of the list elements
        Fixtures.write(dir, "ops/ops.graphql", """
            query Ids($after: [Long!], $min: Long!, $max: Long) { ids(after: $after) total(min: $min) count(max: $max) Long: item { id } }
            """);

        ClientGenerator.generate(config(false, Map.of("Long", "long")));

        Path classes = dir.resolve("classes");
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), classes));
        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader())) {
            Class<?> query = loader.loadClass("example.client.IdsQuery");
            // a nullable value is the wrapper, which can be null
            assertEquals(List.of("java.util.List<java.lang.Long>", "long", "java.lang.Long", "example.client.IdsQuery$Long"),
                Arrays.stream(query.getRecordComponents()).map(c -> c.getGenericType().getTypeName()).toList());
            Class<?> variables = loader.loadClass("example.client.IdsQuery$Variables");
            assertEquals(List.of("java.util.List<java.lang.Long>", "long", "java.lang.Long"),
                Arrays.stream(variables.getRecordComponents()).map(c -> c.getGenericType().getTypeName()).toList());
        }
    }

    @Test
    void aRecordWithAsManyComponentsAsAConstructorCanTakeCompiles() throws Exception {
        writeWideSelection(254);

        ClientGenerator.generate(config(false, Map.of()));

        Path classes = dir.resolve("classes");
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), classes));
        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader())) {
            assertEquals(254, loader.loadClass("example.client.WideQuery$Wide").getRecordComponents().length);
        }
    }

    private void writeWideSelection(int fields) throws Exception {
        StringBuilder type = new StringBuilder("type Query {\n  wide: Wide\n}\ntype Wide {\n");
        StringBuilder selection = new StringBuilder("query Wide {\n  wide {");
        for (int i = 1; i <= fields; i++) {
            type.append("  f").append(i).append(": String\n");
            selection.append(" f").append(i);
        }
        Fixtures.write(dir, "schema.graphqls", type.append("}\n").toString());
        Fixtures.write(dir, "ops/ops.graphql", selection.append(" }\n}\n").toString());
    }

    @Test
    void fieldMappingOfAnObjectAppliesToFragmentsOnItsInterfaces() {
        Fixtures.write(dir, "schema.graphqls", """
            type Query { item: Item, priced: Priced }
            interface Priced { price: Money, tax: Money }
            type Item implements Priced { price: Money, tax: Money }
            scalar Money
            """);
        Fixtures.write(dir, "ops/ops.graphql", """
            query FragmentFirst { item { ...Prices price } }
            query FieldFirst { item { price ...Prices } }
            query FragmentOnly { item { ...Prices } }
            query Interface { priced { price ... on Item { tax } } }
            fragment Prices on Priced { price tax }
            """);

        ClientGenerator.generate(config(false, Map.of("Item.price", "java.math.BigDecimal", "Item.tax", "java.lang.Long",
            "Priced.price", "java.lang.String", "Priced.tax", "java.lang.String")));

        Path pkg = dir.resolve("out/example/client");
        for (String operation : List.of("FragmentFirst", "FieldFirst", "FragmentOnly")) {
            String source = Fixtures.read(pkg.resolve(operation + "Query.java"));
            assertTrue(source.contains("@Nullable BigDecimal price"), source);
            assertTrue(source.contains("@Nullable Long tax"), source);
        }
        String source = Fixtures.read(pkg.resolve("InterfaceQuery.java"));
        assertTrue(source.contains("@Nullable String price"), source);
        assertTrue(source.contains("@Nullable Long tax"), source);

        ClientGenerator.generate(config(false, Map.of("Priced.price", "java.math.BigDecimal", "Item.price", " ")));
        for (String operation : List.of("FragmentFirst", "FieldFirst", "FragmentOnly")) {
            source = Fixtures.read(pkg.resolve(operation + "Query.java"));
            assertTrue(source.contains("@Nullable BigDecimal price"), source);
        }
    }

    @Test
    void fieldMappingDoesNotDependOnTheOrderOfTheSelections() {
        Fixtures.write(dir, "schema.graphqls", """
            type Query { item: Item, priced: Priced }
            interface Priced { price: Money }
            type Item implements Priced { price: Money }
            type Service implements Priced { price: Money }
            scalar Money
            """);
        Fixtures.write(dir, "ops/ops.graphql", """
            query PricedFirst { item { ... on Priced { price } price } }
            query ItemFirst { item { price ... on Priced { price } } }
            query InterfaceFirst { priced { price ... on Item { price } } }
            query ObjectFirst { priced { ... on Item { price } price } }
            """);

        ClientGenerator.generate(config(false, Map.of("Priced.price", "java.math.BigDecimal")));

        Path pkg = dir.resolve("out/example/client");
        for (String operation : List.of("PricedFirst", "ItemFirst", "InterfaceFirst", "ObjectFirst")) {
            String source = Fixtures.read(pkg.resolve(operation + "Query.java"));
            assertTrue(source.contains("@Nullable BigDecimal price"), source);
        }

        ClientGenerator.generate(config(false, Map.of("Priced.price", "java.math.BigDecimal", "Item.price", "java.lang.Long")));
        // a mapping of the interface is for the values of all its objects
        for (String operation : List.of("InterfaceFirst", "ObjectFirst")) {
            String source = Fixtures.read(pkg.resolve(operation + "Query.java"));
            assertTrue(source.contains("@Nullable BigDecimal price"), source);
        }
    }

    @Test
    void fieldMappingsThatDifferBetweenTheObjectsOfASelectionFailTheGeneration() {
        writePublications("""
            query InterfaceFirst { publication { published ... on Book { published } } }
            query ObjectFirst { publication { ... on Book { published } published } }
            query InterfaceOnly { publication { published } }
            query Objects { publication { ... on Magazine { published } ... on Book { published } } }
            query Union { any { ... on Book { on: published } ... on Film { on: released } } }
            """);

        GraphQLSourceException e = assertThrows(GraphQLSourceException.class, () -> ClientGenerator.generate(config(false,
            Map.of("Date", "java.time.LocalDate", "Book.published", "java.time.Instant"))));

        assertEquals(5, e.getProblems().size(), e.getMessage());
        assertTrue(e.getMessage().contains("ops.graphql:1:38: The field published of Publication has one Java type in the generated record,"
            + " but is mapped to java.time.Instant for Book, java.time.LocalDate for Magazine. Give it an alias in a fragment on each of"
            + " these types, or map Publication.published to a type that suits them all"), e.getMessage());
        assertTrue(e.getMessage().contains("The field on of Any has one Java type in the generated record, but is mapped to java.time.Instant"
            + " for Book, java.time.LocalDate for Film. Give it an alias in a fragment on each of these types"), e.getMessage());
        assertFalse(Files.exists(dir.resolve("out/example/client")));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "java.util.Map<java.lang.String, ? extends java.util.List<String>>|java.util.Map< String,? extends  java.util.List< java.lang.String > >|@Nullable Map<String, ? extends List<String>>",
        "Comparable<String>|java.lang.Comparable<java.lang.String>|@Nullable Comparable<String>",
        "java.util.List<Number>|java.util.List<java.lang.Number>|@Nullable List<Number>",
        "Thread.State|java.lang.Thread.State|Thread. @Nullable State"})
    void fieldMappingsOfTheObjectsOfASelectionAgreeHoweverTheirTypeIsWritten(String type, String same, String component) {
        writePublications("query Publication { publication { published } }");

        ClientGenerator.generate(config(false, Map.of("Book.published", type, "Magazine.published", same)));

        String source = Fixtures.read(dir.resolve("out/example/client/PublicationQuery.java"));
        assertTrue(source.contains(component + " published"), source);
    }

    @Test
    void fieldMappingsOfTheObjectsOfASelectionThatAgreeOrHaveAnAliasApply() {
        writePublications("""
            query Aliases { publication { ... on Book { instant: published } ... on Magazine { published } } }
            query OfOne { publication { ... on Book { published ... on Publication { published } } } }
            query OfOneInAnInterface { publication { ... on Book { ... on Publication { published } } } }
            query OfNone { any { ... on Film { released } ... on Magazine { published } } }
            """);

        ClientGenerator.generate(config(false, Map.of("Date", "java.time.LocalDate", "Book.published", "java.time.Instant")));

        Path pkg = dir.resolve("out/example/client");
        String aliases = Fixtures.read(pkg.resolve("AliasesQuery.java"));
        assertTrue(aliases.contains("@Nullable Instant instant"), aliases);
        assertTrue(aliases.contains("@Nullable LocalDate published"), aliases);
        for (String operation : List.of("OfOne", "OfOneInAnInterface")) {
            String source = Fixtures.read(pkg.resolve(operation + "Query.java"));
            assertTrue(source.contains("@Nullable Instant published"), source);
        }

        writePublications("query InterfaceFirst { publication { published ... on Book { published } } }");
        // the same type, written differently, and a mapping for all objects of the interface
        for (Map<String, String> scalars : List.of(Map.of("Date", "Integer", "Book.published", "int"),
                Map.of("Date", "java.time.LocalDate", "Book.published", "java.time.Instant", "Publication.published", "java.lang.Integer"))) {
            ClientGenerator.generate(config(false, scalars));
            String source = Fixtures.read(pkg.resolve("InterfaceFirstQuery.java"));
            assertTrue(source.contains("@Nullable Integer published"), source);
        }
    }

    @Test
    void fieldMappingsOfTwoInterfacesThatDifferFailTheGeneration() {
        writePriced("""
            query OfAnObject { item { ... on Priced { price } ... on Costed { price } } }
            query OfAUnion { any { ... on Costed { price } ... on Priced { price } } }
            """);
        Map<String, String> scalars = Map.of("Priced.price", "java.math.BigDecimal", "Costed.price", "java.lang.Long");

        GraphQLSourceException e = assertThrows(GraphQLSourceException.class, () -> ClientGenerator.generate(config(false, scalars)));

        assertEquals(2, e.getProblems().size(), e.getMessage());
        assertTrue(e.getMessage().contains("The field price of Item has one Java type in the generated record, but is mapped to"
            + " java.lang.Long for Costed, java.math.BigDecimal for Priced. Map it to the same type for each, or give it an alias in one of"
            + " the fragments, or map Item.price"), e.getMessage());
        assertTrue(e.getMessage().contains("The field price of Any has one Java type"), e.getMessage());

        writePriced("query OfAnObject { item { ... on Priced { price } ... on Costed { price } } }");
        ClientGenerator.generate(config(false, Map.of("Priced.price", "java.math.BigDecimal", "Costed.price", "java.lang.Long",
            "Item.price", "java.lang.String")));
        String source = Fixtures.read(dir.resolve("out/example/client/OfAnObjectQuery.java"));
        assertTrue(source.contains("@Nullable String price"), source);
    }

    private void writePriced(String operations) {
        Fixtures.write(dir, "schema.graphqls", """
            type Query { priced: Priced, any: Any, item: Item }
            interface Priced { price: Money }
            interface Costed { price: Money }
            type Item implements Priced & Costed { price: Money }
            type Service implements Priced & Costed { price: Money }
            union Any = Item | Service
            scalar Money
            """);
        Fixtures.write(dir, "ops/ops.graphql", operations);
    }

    @Test
    void aFragmentOnAnotherInterfaceKeepsTheMappingOfTheInterfaceAroundIt() {
        writePriced("""
            query Alone { priced { price } }
            query Around { priced { price ... on Costed { price } } }
            query FragmentFirst { priced { ... on Costed { price } ... on Priced { price } } }
            query Nested { any { ... on Priced { ... on Costed { price } price } } }
            query OfAnObject { any { ... on Item { ... on Priced { price ... on Costed { price } } } } }
            query FragmentOnly { priced { ... on Costed { price } } }
            """);

        ClientGenerator.generate(config(false, Map.of("Priced.price", "java.math.BigDecimal", "Costed.price", "java.lang.Long")));

        for (String operation : List.of("Alone", "Around", "FragmentFirst", "Nested", "OfAnObject")) {
            String source = Fixtures.read(dir.resolve("out/example/client/" + operation + "Query.java"));
            assertTrue(source.contains("@Nullable BigDecimal price"), source);
        }
        String source = Fixtures.read(dir.resolve("out/example/client/FragmentOnlyQuery.java"));
        assertTrue(source.contains("@Nullable Long price"), source);
    }

    @Test
    void aScalarWithoutMappingIsReportedIfAnotherObjectOfTheSelectionHasOneToObject() {
        writePublications("query Publication { publication { published } }");
        Map<String, String> scalars = Map.of("Book.published", "java.lang.Object");

        ClientGenerator.Result result = ClientGenerator.generate(config(false, scalars));
        assertEquals(List.of("The scalar Date has no Java type mapping and is generated as Object"), result.warnings());

        GraphQLSourceException e = assertThrows(GraphQLSourceException.class, () -> ClientGenerator.generate(new ClientGeneratorConfig(
            List.of(dir.resolve("schema.graphqls")), List.of(dir.resolve("ops")), dir.resolve("out"), "example.client", false, scalars, dir,
            NullabilityMode.JSPECIFY, true, ClientGeneratorConfig.DEFAULT_STYLE)));
        assertEquals(1, e.getProblems().size(), e.getMessage());
        assertTrue(e.getMessage().contains("The scalar Date has no Java type mapping"), e.getMessage());
    }

    private void writePublications(String operations) {
        Fixtures.write(dir, "schema.graphqls", """
            type Query { publication: Publication, any: Any }
            interface Publication { published: Date }
            type Book implements Publication { published: Date }
            type Magazine implements Publication { published: Date }
            type Film { released: Date }
            union Any = Book | Magazine | Film
            scalar Date
            """);
        Fixtures.write(dir, "ops/ops.graphql", operations);
    }

    @Test
    void packageNamesMustBeValidJavaPackageNames() {
        for (String packageName : List.of("example.class", "example.true", "null.client", "example._", "example.1st", "example..client")) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> new ClientGeneratorConfig(List.of(),
                List.of(), dir.resolve("out"), packageName, false, Map.of(), dir), packageName);
            assertTrue(e.getMessage().contains(packageName), e.getMessage());
        }
        // restricted identifiers, unlike keywords, may name a package
        assertEquals("example.record.var", new ClientGeneratorConfig(List.of(), List.of(), dir.resolve("out"), " example.record.var ",
            false, Map.of(), dir).packageName());
    }

    @Test
    void siblingRecordsWhoseNamesDifferOnlyInCaseGetDistinctNames() throws Exception {
        Fixtures.write(dir, "schema.graphqls", """
            type Query {
              item(id: ID!): Item
            }
            type Item {
              id: ID!
            }
            """);
        Fixtures.write(dir, "ops/ops.graphql", """
            query Get($id: ID!) {
              URL: item(id: $id) { id }
              Url: item(id: $id) { id }
              VARIABLES: item(id: $id) { id }
            }
            """);

        ClientGenerator.generate(config(false, Map.of()));

        // their class files would be one file on a case-insensitive file system, as would GetQuery$Variables
        Path classes = dir.resolve("classes");
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), classes));
        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader())) {
            Class<?> query = loader.loadClass("example.client.GetQuery");
            assertEquals(List.of("example.client.GetQuery$URL", "example.client.GetQuery$Url2", "example.client.GetQuery$VARIABLES2"),
                Arrays.stream(query.getRecordComponents()).map(c -> c.getType().getName()).toList());
        }
    }

    @Test
    void typesWhoseNamesDifferOnlyInCaseFail() throws Exception {
        Fixtures.write(dir, "schema.graphqls", """
            type Query {
              hello: String
            }
            """);
        Fixtures.write(dir, "ops/ops.graphql", """
            query GetURL { hello }
            query GetUrl { hello }
            """);

        // on a case-insensitive file system, one source would replace the other
        GraphQLSourceException e = assertThrows(GraphQLSourceException.class, () -> ClientGenerator.generate(config(false, Map.of())));

        assertEquals(1, e.getProblems().size(), e.getMessage());
        assertTrue(e.getMessage().contains("The generated types GetURLQuery and GetUrlQuery differ only in case"), e.getMessage());
        assertFalse(Files.exists(dir.resolve("out")), "nothing was written");
    }

    @Test
    void introspectionEnumsAreGeneratedLikeTheOthers() throws Exception {
        Fixtures.write(dir, "schema.graphqls", """
            type Query {
              hello: String
            }
            """);
        Fixtures.write(dir, "ops/ops.graphql", """
            query Kinds {
              __schema { types { name kind } directives { locations } }
            }
            """);

        ClientGenerator.Result result = ClientGenerator.generate(config(false, Map.of()));

        assertEquals(List.of("KindsQuery.java", "__DirectiveLocation.java", "__TypeKind.java", "package-info.java"),
            result.files().stream().map(f -> f.getFileName().toString()).toList());
        Path classes = dir.resolve("classes");
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), classes));
        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader())) {
            Class<?> types = loader.loadClass("example.client.KindsQuery$Schema$Types");
            assertEquals(List.of("java.lang.String", "example.client.__TypeKind"),
                Arrays.stream(types.getRecordComponents()).map(c -> c.getType().getName()).toList());
            assertTrue(loader.loadClass("example.client.__TypeKind").isEnum());
        }
    }

    @Test
    void namesThatStartWithAnUnderscoreAndADigitKeepAnUnderscore() throws Exception {
        Fixtures.write(dir, "schema.graphqls", """
            type Query {
              item(id: ID!): Item
            }
            type Item {
              id: ID!
              parent: Item
            }
            """);
        Fixtures.write(dir, "ops/ops.graphql", """
            query _1 {
              _1: item(id: "1") { id _2: parent { id } }
            }
            """);

        ClientGenerator.Result result = ClientGenerator.generate(config(false, Map.of()));

        assertEquals(List.of("_1Query.java", "package-info.java"), result.files().stream().map(f -> f.getFileName().toString()).toList());
        Path classes = dir.resolve("classes");
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), classes));
        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader())) {
            Class<?> query = loader.loadClass("example.client._1Query");
            assertEquals(List.of("example.client._1Query$_1"),
                Arrays.stream(query.getRecordComponents()).map(c -> c.getType().getName()).toList());
            Class<?> item = loader.loadClass("example.client._1Query$_1");
            assertEquals(List.of("java.lang.String", "example.client._1Query$_1$_2"),
                Arrays.stream(item.getRecordComponents()).map(c -> c.getType().getName()).toList());
        }
    }

    @Test
    void suffixedTypeNamesDoNotHideAPackageEither() throws Exception {
        Fixtures.write(dir, "schema.graphqls", """
            type Query {
              item(filter: Variables): Item
            }
            type Item {
              kind: java
            }
            enum java { JDK }
            input Variables { kind: java }
            """);
        Fixtures.write(dir, "ops/ops.graphql", """
            query GetItem($filter: Variables) {
              item(filter: $filter) { kind }
            }
            """);

        // java_ is the first identifier of java_.client.Variables, which the operation's own Variables refers to
        ClientGenerator.Result result = ClientGenerator.generate(new ClientGeneratorConfig(List.of(dir.resolve("schema.graphqls")),
            List.of(dir.resolve("ops")), dir.resolve("out"), "java_.client", false, Map.of(), dir));

        assertEquals(List.of("GetItemQuery.java", "Variables.java", "java__.java", "package-info.java"),
            result.files().stream().map(f -> f.getFileName().toString()).toList());
        Path classes = dir.resolve("classes");
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), classes));
        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader())) {
            Class<?> variables = loader.loadClass("java_.client.GetItemQuery$Variables");
            assertEquals(List.of("java_.client.Variables"),
                Arrays.stream(variables.getRecordComponents()).map(c -> c.getType().getName()).toList());
            Class<?> item = loader.loadClass("java_.client.GetItemQuery$Item");
            assertEquals(List.of("java_.client.java__"),
                Arrays.stream(item.getRecordComponents()).map(c -> c.getType().getName()).toList());
        }
    }

    @Test
    void qualifiesTheTypesThatGeneratedTypesShadow() throws Exception {
        Fixtures.write(dir, "schema.graphqls", """
            type Query {
              item(filter: Variables, kind: Integer): Item
            }
            type Item {
              count: Int
              ratio: Float
              label: String
              kind: Integer
              level: Double
              thing: Object
              list: List
              serdeable: Serdeable
              tags: [String!]
              extra: Json
            }
            enum Integer { ONE TWO }
            enum Double { HIGH LOW }
            enum Object { THING }
            enum List { FIRST }
            enum Serdeable { YES }
            input Variables { kind: Integer, count: Int, tags: [String!] }
            scalar Json
            """);
        Fixtures.write(dir, "ops/ops.graphql", """
            query GetItem($filter: Variables, $kind: Integer) {
              item(filter: $filter, kind: $kind) { count ratio label kind level thing list serdeable tags extra }
            }
            """);

        ClientGenerator.generate(config(true, Map.of()));

        Path classes = dir.resolve("classes");
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), classes));
        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader())) {
            Class<?> item = loader.loadClass("example.client.GetItemQuery$Item");
            assertEquals(List.of("java.lang.Integer", "java.lang.Double", "java.lang.String", "example.client.Integer", "example.client.Double",
                    "example.client.Object", "example.client.List", "example.client.Serdeable", "java.util.List", "java.lang.Object"),
                Arrays.stream(item.getRecordComponents()).map(c -> c.getType().getName()).toList());
            assertTrue(item.isAnnotationPresent(io.micronaut.serde.annotation.Serdeable.class));

            // the variables of the operation take the generated Variables input
            Class<?> input = loader.loadClass("example.client.Variables");
            Class<?> integer = loader.loadClass("example.client.Integer");
            Class<?> variables = loader.loadClass("example.client.GetItemQuery$Variables");
            assertEquals(List.of(input, integer), Arrays.stream(variables.getRecordComponents()).map(RecordComponent::getType).toList());
            Object filter = input.getDeclaredConstructors()[0].newInstance(integer.getEnumConstants()[0], 1, List.of("a"));
            Object value = variables.getDeclaredConstructors()[0].newInstance(filter, integer.getEnumConstants()[1]);
            assertEquals(filter, variables.getRecordComponents()[0].getAccessor().invoke(value));
        }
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

    @Test
    void jspecifyNullabilityAnnotationsCoverFieldsListsAndConditions() throws Exception {
        Fixtures.write(dir, "schema.graphqls", """
            type Query {
              item: Item
              items: [Item]
              requiredItems: [Item!]!
              tags(a: [String], b: [String!]!): [String]
              requiredTags: [String!]!
              search: [SearchResult!]!
            }
            type Item {
              id: ID!
              note: String
            }
            type Other {
              label: String!
            }
            union SearchResult = Item | Other
            """);
        Fixtures.write(dir, "ops/ops.graphql", """
            query Inspect($withNote: Boolean!, $nullableList: [String], $requiredList: [String!]!) {
              item { id note @include(if: $withNote) }
              items { id }
              requiredItems { id }
              tags(a: $nullableList, b: $requiredList)
              requiredTags
              search { __typename ... on Item { id } ... on Other { label } }
            }
            """);

        ClientGenerator.Result result = ClientGenerator.generate(config(false, Map.of()));

        assertTrue(result.files().stream().anyMatch(f -> f.getFileName().toString().equals("package-info.java")));
        String pkgInfo = Fixtures.read(dir.resolve("out/example/client/package-info.java"));
        assertTrue(pkgInfo.contains("@NullMarked"), pkgInfo);
        String source = Fixtures.read(dir.resolve("out/example/client/InspectQuery.java"));
        assertTrue(source.contains("List<@Nullable String> tags"), source);
        assertTrue(source.contains("List<String> requiredTags"), source);
        assertTrue(source.contains("@Nullable List<InspectQuery.@Nullable Items> items")
            || source.contains("@Nullable List<InspectQuery. @Nullable Items> items"), source);
        assertTrue(source.contains("List<InspectQuery.RequiredItems> requiredItems"), source);
        assertTrue(source.contains("List<@Nullable String> nullableList")
            || source.contains("@Nullable List<@Nullable String> nullableList"), source);
        assertTrue(source.contains("List<String> requiredList"), source);
        assertTrue(source.contains("@Nullable String label"), source);
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), dir.resolve("classes")));
    }

    @Test
    void deferredFieldsAreNullableAsTheFirstSnapshotLeavesThemOut() throws Exception {
        Fixtures.write(dir, "schema.graphqls", """
            directive @defer(if: Boolean! = true, label: String) on FRAGMENT_SPREAD | INLINE_FRAGMENT
            type Query { book: Book! }
            type Book { id: ID! title: String! isbn: String! pages: String! genre: String! author: Author! }
            type Author { name: String! bio: String! born: String! }
            """);
        Fixtures.write(dir, "ops/ops.graphql", """
            query Deferred($later: Boolean!) {
              book {
                id
                title
                ... @defer { title isbn author { name ... @defer { born } } }
                ... @defer(if: false) { pages }
                ...Later @defer(if: $later)
              }
            }
            fragment Later on Book { genre author { bio } }
            """);

        ClientGenerator.generate(config(false, Map.of()));

        String source = Fixtures.read(dir.resolve("out/example/client/DeferredQuery.java"));
        assertTrue(source.contains("String id"), source);
        // also selected outside of the deferred fragment, or in one that is not deferred
        for (String present : List.of("id", "title", "pages")) {
            assertFalse(source.contains("@Nullable String " + present), present + " in " + source);
        }
        // each deferred fragment that selects the author arrives without the fields of the other
        for (String deferred : List.of("isbn", "genre", "name", "bio", "born")) {
            assertTrue(source.contains("@Nullable String " + deferred), deferred + " in " + source);
        }
        assertTrue(source.contains("Nullable Author author"), source);
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), dir.resolve("classes")));
    }

    @Test
    void nullabilityModeNoneOmitsAnnotationsAndPackageInfo() {
        Fixtures.write(dir, "schema.graphqls", Fixtures.SCHEMA);
        Fixtures.write(dir, "ops/ops.graphql", "query Find($id: ID!) { book(id: $id) { id title genre } }");

        ClientGeneratorConfig cfg = new ClientGeneratorConfig(
            List.of(dir.resolve("schema.graphqls")), List.of(dir.resolve("ops")),
            dir.resolve("out"), "example.client", false, Map.of(), dir,
            NullabilityMode.NONE, false, ClientGeneratorConfig.DEFAULT_STYLE
        );
        ClientGenerator.Result result = ClientGenerator.generate(cfg);

        assertEquals(List.of("FindQuery.java", "Genre.java"),
            result.files().stream().map(f -> f.getFileName().toString()).toList());
        String source = Fixtures.read(dir.resolve("out/example/client/FindQuery.java"));
        assertFalse(source.contains("Nullable"), source);
        assertFalse(source.contains("jspecify"), source);
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), dir.resolve("classes")));
    }

    @Test
    void typeFieldScalarMappingOverridesScalarMapping() {
        Fixtures.write(dir, "schema.graphqls", """
            type Query { book: Book }
            type Book { published: Date, updated: Date }
            scalar Date
            """);
        Fixtures.write(dir, "ops/ops.graphql", "query GetBook { book { published updated } }");

        ClientGenerator.generate(config(false, Map.of(
            "Date", "java.time.LocalDate",
            "Book.published", "java.time.Instant"
        )));

        String source = Fixtures.read(dir.resolve("out/example/client/GetBookQuery.java"));
        assertTrue(source.contains("@Nullable Instant published"), source);
        assertTrue(source.contains("@Nullable LocalDate updated"), source);
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), dir.resolve("classes")));
    }

    @Test
    void classpathScalarsPropertiesIsDiscoveredAndOverriddenByConfig() throws Exception {
        Path resources = dir.resolve("cp");
        Fixtures.write(resources, "META-INF/micronaut/graphql/scalars.properties", """
            # Test scalar descriptors matching graphql-processor contract
            java.time.LocalDate=Date
            java.util.UUID=UUID
            """);
        Fixtures.write(dir, "schema.graphqls", """
            type Query { doc: Doc }
            type Doc { id: UUID!, created: Date }
            scalar Date
            scalar UUID
            """);
        Fixtures.write(dir, "ops/ops.graphql", "query GetDoc { doc { id created } }");

        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {resources.toUri().toURL()}, previous)) {
            Thread.currentThread().setContextClassLoader(loader);
            ClientGenerator.Result result = ClientGenerator.generate(config(false, Map.of("Date", "java.time.OffsetDateTime")));
            assertTrue(result.warnings().isEmpty(), result.warnings().toString());
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }

        String source = Fixtures.read(dir.resolve("out/example/client/GetDocQuery.java"));
        assertTrue(source.contains("UUID id"), source);
        assertTrue(source.contains("@Nullable OffsetDateTime created"), source);
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), dir.resolve("classes")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"long", "Integer", "java.util.UUID", "byte[]", "java.util.List<java.lang.String[]>[][]",
        "java.util.Map<java.lang.String, ?>", "java.util.Map<? super java.lang.Integer, java.util.List<? extends java.lang.Number>>",
        " java.util.Map < String , Object > "})
    void aScalarMapsToAnyJavaType(String type) {
        assertEquals(type.strip(), config(false, Map.of("JSON", type)).javaTypeOfScalar("JSON"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "java.util.List<java.lang.Long>|java.util.List<java.lang.Long>",
        "java.util.Map<java.lang.String, ?>|java.util.Map<java.lang.String, ?>",
        "java.util.Map<? super java.lang.Integer, java.util.List<? extends java.lang.Number>>|java.util.Map<? super java.lang.Integer, java.util.List<? extends java.lang.Number>>",
        "Comparable<String>|java.lang.Comparable<java.lang.String>",
        "Number|java.lang.Number",
        "Thread.State|java.lang.Thread$State",
        "java.util.Map.Entry<String, int[]>|java.util.Map$Entry<java.lang.String, int[]>",
        "java.util.List<java.lang.String[]>[][]|java.util.List<java.lang.String[]>[][]",
        "byte[]|byte[]",
        "java.time.Instant[]|java.time.Instant[]"})
    void theTypeOfAScalarIsThatOfTheGeneratedComponent(String type, String expected) throws Exception {
        Fixtures.write(dir, "schema.graphqls", "type Query { value: JSON, required: JSON!, many: [JSON!]! } scalar JSON");
        Fixtures.write(dir, "ops/ops.graphql", "query Values { value required many }");

        ClientGenerator.generate(config(false, Map.of("JSON", type)));

        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), dir.resolve("classes")), Fixtures.read(dir.resolve("out/example/client/ValuesQuery.java")));
        try (URLClassLoader loader = new URLClassLoader(new URL[] {dir.resolve("classes").toUri().toURL()}, getClass().getClassLoader())) {
            assertEquals(List.of(expected, expected, "java.util.List<" + expected + ">"),
                Arrays.stream(loader.loadClass("example.client.ValuesQuery").getRecordComponents())
                    .map(component -> component.getGenericType().getTypeName()).toList());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"a b", "java.util.", "class", "List<", "List<>", "List<String", "List<String>>", "Map<String,>", "String[",
        "String) { } static { } record A(int", "String; int b", "List<?String>", "String/**/", "@Deprecated String",
        "java.util.List<int>", "java.util.List<? extends int>", "java.util.List<? super boolean>", "int<String>"})
    void aScalarMapsToNothingThatIsNotAJavaType(String type) throws Exception {
        Map<String, String> scalars = Map.of("JSON", type);
        assertThrows(IllegalArgumentException.class, () -> config(false, scalars));

        Path resources = dir.resolve("cp");
        Fixtures.write(resources, "META-INF/micronaut/graphql/scalars.properties", "# scalars\n" + type + "=JSON\n");
        try (URLClassLoader loader = new URLClassLoader(new URL[] {resources.toUri().toURL()}, null)) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ClientGeneratorConfig.loadClasspathScalars(loader));
            assertTrue(e.getMessage().startsWith("Invalid Java type in ") && e.getMessage().contains(" at line 2: "), e.getMessage());
        }
    }

    @Test
    void theFirstMappingOfAScalarOnTheClassPathWinsWhereverItsEntriesAre() throws Exception {
        for (List<String> directories : List.of(List.of("a", "b"), List.of("z", "y"))) {
            URL[] classPath = new URL[2];
            for (int i = 0; i < 2; i++) {
                Path resources = dir.resolve(directories.get(i));
                Fixtures.write(resources, "META-INF/micronaut/graphql/scalars.properties", List.of("java.time.Instant", "java.util.Date").get(i) + "=Date\n");
                classPath[i] = resources.toUri().toURL();
            }
            try (URLClassLoader loader = new URLClassLoader(classPath, null)) {
                assertEquals(Map.of("Date", "java.time.Instant"), ClientGeneratorConfig.loadClasspathScalars(loader), directories.toString());
            }
        }
    }

    @Test
    void uploadsAreRefusedInVariablesAndInputObjects() {
        Fixtures.write(dir, "schema.graphqls", """
            scalar Upload
            type Query { a: String }
            type Mutation { send(files: [Upload!]!, message: MessageInput): String }
            input MessageInput { text: String! attachments: [AttachmentInput!] }
            input AttachmentInput { name: String! file: Upload }
            """);
        Fixtures.write(dir, "ops/ops.graphql",
            "mutation Send($files: [Upload!]!, $message: MessageInput) { send(files: $files, message: $message) }");

        // a mapping does not make the client upload files
        for (Map<String, String> scalars : List.of(Map.<String, String>of(), Map.of("Upload", "java.lang.String"))) {
            ClientGeneratorConfig config = config(true, scalars);
            GraphQLSourceException e = assertThrows(GraphQLSourceException.class, () -> ClientGenerator.generate(config));

            assertTrue(e.getMessage().contains("ops.graphql:1:15: The variable $files of the operation Send takes an Upload, but the"
                + " generated client does not support uploads"), e.getMessage());
            assertTrue(e.getMessage().contains("schema.graphqls:5:39: The input field AttachmentInput.file takes an Upload, but the"
                + " generated client does not support uploads"), e.getMessage());
            assertFalse(Files.exists(dir.resolve("out")));
        }
    }

    @Test
    void uploadsThatNoOperationUsesAreNotRefused() throws Exception {
        Fixtures.write(dir, "schema.graphqls", """
            scalar Upload
            type Query { a: String }
            type Mutation { send(file: Upload!): String }
            """);
        Fixtures.write(dir, "ops/ops.graphql", "query A { a }");

        ClientGenerator.Result result = ClientGenerator.generate(config(true, Map.of()));

        assertEquals(List.of(), List.copyOf(result.warnings()));
    }

    @Test
    void failOnUnmappedScalarsThrowsWithoutWritingFiles() {
        Fixtures.write(dir, "schema.graphqls", Fixtures.SCHEMA);
        Fixtures.write(dir, "ops/ops.graphql", "query GetBook { book(id: \"1\") { id published } }");

        ClientGeneratorConfig cfg = new ClientGeneratorConfig(
            List.of(dir.resolve("schema.graphqls")), List.of(dir.resolve("ops")),
            dir.resolve("out"), "example.client", false, Map.of(), dir,
            NullabilityMode.JSPECIFY, true, ClientGeneratorConfig.DEFAULT_STYLE
        );
        GraphQLSourceException e = assertThrows(GraphQLSourceException.class, () -> ClientGenerator.generate(cfg));

        assertTrue(e.getMessage().contains("The scalar Date has no Java type mapping"), e.getMessage());
        assertFalse(Files.exists(dir.resolve("out")));
    }

    @Test
    void unknownStyleThrowsAndCustomEmitterSpiIsInvoked() throws Exception {
        Fixtures.write(dir, "schema.graphqls", "type Query { ping: String! }");
        Fixtures.write(dir, "ops/ops.graphql", "query Ping { ping }");

        ClientGeneratorConfig badStyle = new ClientGeneratorConfig(
            List.of(dir.resolve("schema.graphqls")), List.of(dir.resolve("ops")),
            dir.resolve("out"), "example.client", false, Map.of(), dir,
            NullabilityMode.JSPECIFY, false, "nonexistent"
        );
        IllegalArgumentException iae = assertThrows(IllegalArgumentException.class, () -> ClientGenerator.generate(badStyle));
        assertTrue(iae.getMessage().contains("Unknown GraphQL client style 'nonexistent'"), iae.getMessage());
        assertTrue(iae.getMessage().contains("records"), iae.getMessage());

        Path spiDir = dir.resolve("spi");
        Fixtures.write(spiDir, "META-INF/services/" + ClientEmitter.class.getName(), StubEmitter.class.getName() + "\n");
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {spiDir.toUri().toURL()}, previous)) {
            Thread.currentThread().setContextClassLoader(loader);
            ClientGeneratorConfig custom = new ClientGeneratorConfig(
                List.of(dir.resolve("schema.graphqls")), List.of(dir.resolve("ops")),
                dir.resolve("out"), "example.client", false, Map.of(), dir,
                NullabilityMode.JSPECIFY, false, "stub"
            );
            ClientGenerator.Result result = ClientGenerator.generate(custom);
            assertEquals(List.of("Stub.java"), result.files().stream().map(f -> f.getFileName().toString()).toList());
            assertTrue(Fixtures.read(dir.resolve("out/example/client/Stub.java")).contains("// stub for example.client"));
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }
    }

    @Test
    void dollarSignsInSchemaDescriptionsAreKept() {
        Fixtures.write(dir, "schema.graphqls", """
            type Query {
              "Price in $USD, formatted as $1,000.00"
              price(limit: Limit, currency: Currency): String!
            }
            "At most $5"
            input Limit {
              "The $ amount"
              amount: Int
            }
            "Shown as $L"
            enum Currency {
              "The $$ sign"
              USD
            }
            """);
        Fixtures.write(dir, "ops/ops.graphql",
            "query Price($limit: Limit, $currency: Currency) { price(limit: $limit, currency: $currency) }");

        ClientGenerator.generate(config(false, Map.of()));

        Path pkg = dir.resolve("out/example/client");
        String query = Fixtures.read(pkg.resolve("PriceQuery.java"));
        assertTrue(query.contains("@param price Price in $USD, formatted as $1,000.00\n"), query);
        String limit = Fixtures.read(pkg.resolve("Limit.java"));
        assertTrue(limit.contains(" * At most $5\n"), limit);
        assertTrue(limit.contains("@param amount The $ amount\n"), limit);
        String currency = Fixtures.read(pkg.resolve("Currency.java"));
        assertTrue(currency.contains(" * Shown as $L\n"), currency);
        assertTrue(currency.contains(" * The $$ sign\n"), currency);
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), dir.resolve("classes")));
    }

    @Test
    void siblingShadowedJavaLangTypeWithoutDirectReferenceCompiles() throws Exception {
        Fixtures.write(dir, "schema.graphqls", """
            type Query {
              kind: Integer
              count: Int!
            }
            enum Integer { ONE }
            """);
        Fixtures.write(dir, "ops/ops.graphql", """
            query Kind { kind }
            query Count { count }
            """);

        ClientGenerator.generate(config(false, Map.of()));

        Path classes = dir.resolve("classes");
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), classes));
        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader())) {
            assertEquals(java.lang.Integer.class, loader.loadClass("example.client.CountQuery").getRecordComponents()[0].getType());
            assertEquals(loader.loadClass("example.client.Integer"),
                loader.loadClass("example.client.KindQuery").getRecordComponents()[0].getType());
        }
    }

    @Test
    void enumOrgAndNullableDoNotBreakJSpecifyCompilation() throws Exception {
        Fixtures.write(dir, "schema.graphqls", """
            type Query {
              unit: org
              flag: Nullable
              note: String
            }
            enum org { ACME }
            enum Nullable { YES NO }
            """);
        Fixtures.write(dir, "ops/ops.graphql", "query Check { unit flag note }");

        ClientGenerator.Result result = ClientGenerator.generate(config(false, Map.of()));

        assertEquals(List.of("CheckQuery.java", "Nullable_.java", "org_.java", "package-info.java"),
            result.files().stream().map(f -> f.getFileName().toString()).toList());
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), dir.resolve("classes")));
    }

    @Test
    void generatingAgainWritesOnlyTheFilesThatChange() throws Exception {
        generate(true, Map.of());
        Path pkg = dir.resolve("out/example/client");
        FileTime old = FileTime.from(Instant.parse("2020-01-01T00:00:00Z"));
        List<Path> files;
        try (Stream<Path> list = Files.list(pkg)) {
            files = list.toList();
        }
        for (Path file : files) {
            Files.setLastModifiedTime(file, old);
        }
        Files.writeString(pkg.resolve("Genre.java"), ClientGenerator.GENERATED_MARKER + "\nenum Genre {}\n");

        ClientGenerator.Result result = generate(true, Map.of());

        assertEquals(files.size(), result.files().size());
        for (Path file : files) {
            assertEquals(file.endsWith("Genre.java"), !old.equals(Files.getLastModifiedTime(file)), file.toString());
        }
        assertTrue(Fixtures.read(pkg.resolve("Genre.java")).contains("FICTION"));
    }

    @Test
    void aTypeRenamedInCaseOnlyIsWritten() throws Exception {
        Fixtures.write(dir, "schema.graphqls", "type Query { ping: String! }");
        Fixtures.write(dir, "ops/ops.graphql", "query GetPing { ping }");
        ClientGenerator.generate(config(false, Map.of()));
        Fixtures.write(dir, "ops/ops.graphql", "query Getping { ping }");

        ClientGenerator.Result result = ClientGenerator.generate(config(false, Map.of()));

        Path pkg = dir.resolve("out/example/client");
        assertEquals(List.of("GetpingQuery.java", "package-info.java"), fileNames(pkg));
        // the same file as the one of before on a case-insensitive file system
        ClientGenerator.clean(List.of(pkg.resolve("GetPingQuery.java")), result.files());
        assertEquals(List.of("GetpingQuery.java", "package-info.java"), fileNames(pkg));
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), dir.resolve("classes")));
    }

    @Test
    void staleFilesOfAnyExtensionAreDeleted() throws Exception {
        Path stale = Fixtures.write(dir, "out/example/client/OldQuery.kt", ClientGenerator.GENERATED_MARKER + "\nclass OldQuery\n");
        Path handWritten = Fixtures.write(dir, "out/example/client/Helper.kt", "class Helper\n");
        Path binary = Files.write(dir.resolve("out/example/client/data.bin"), new byte[] {(byte) 0xff, (byte) 0xfe, 0});

        generate(true, Map.of());

        assertFalse(Files.exists(stale));
        assertTrue(Files.exists(handWritten));
        assertTrue(Files.exists(binary));

        Path other = Fixtures.write(dir, "out/other/OldQuery.kt", ClientGenerator.GENERATED_MARKER + "\nclass OldQuery\n");
        assertEquals(List.of(other), ClientGenerator.clean(dir.resolve("out/other")));
    }

    @Test
    void anEmitterWritesOnlyToThePackageDirectory() throws Exception {
        for (String name : List.of("../Escaped.java", dir.resolve("Absolute.java").toString(), "nested/Inner.java", "")) {
            GraphQLSourceException e = assertThrows(GraphQLSourceException.class,
                () -> generateWithStub(Map.of(name, "class Escaped {}\n")), name);
            assertTrue(e.getMessage().contains("is not the name of a file of the package"), e.getMessage());
        }
        assertFalse(Files.exists(dir.resolve("out")));
        assertFalse(Files.exists(dir.resolve("Absolute.java")));
    }

    @Test
    void inputsLeaveOutTheNullsThatTheServiceWouldNotTakeAsOmitted() throws Exception {
        Fixtures.write(dir, "schema.graphqls", """
            type Query { book(by: BookBy!, page: Page): String }
            input BookBy @oneOf { id: ID, isbn: String, class: String }
            input Page { limit: Int = 10, size: Int! = 20, after: String }
            """);
        Fixtures.write(dir, "ops/ops.graphql", "query GetBook($by: BookBy!, $page: Page) { book(by: $by, page: $page) }");

        ClientGenerator.generate(config(true, Map.of()));

        Path pkg = dir.resolve("out/example/client");
        String include = "@JsonInclude(JsonInclude.Include.NON_NULL)";
        String bookBy = Fixtures.read(pkg.resolve("BookBy.java"));
        assertEquals(3, bookBy.split(Pattern.quote(include), -1).length - 1, bookBy);
        String page = Fixtures.read(pkg.resolve("Page.java"));
        assertTrue(page.contains("public record Page(\n    " + include + " @Nullable Integer limit,\n    Integer size,\n    @Nullable String after\n)"), page);
        assertFalse(Fixtures.read(pkg.resolve("GetBookQuery.java")).contains("JsonInclude"));
        assertEquals(List.of(), Fixtures.compile(dir.resolve("out"), dir.resolve("classes")));

        ClientGenerator.generate(config(false, Map.of()));
        assertTrue(Fixtures.read(pkg.resolve("BookBy.java")).contains("JsonInclude"));
    }

    public static final class StubEmitter implements ClientEmitter {
        private static Map<String, String> files = Map.of();

        @Override
        public String name() {
            return "stub";
        }

        @Override
        public Map<String, String> emit(ClientModel model) {
            if (!files.isEmpty()) {
                return files;
            }
            return Map.of("Stub.java", "package " + model.packageName() + ";\n// stub for " + model.packageName() + "\npublic final class Stub {}\n");
        }
    }

    private static List<String> fileNames(Path directory) throws Exception {
        try (Stream<Path> list = Files.list(directory)) {
            return list.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }

    private void generateWithStub(Map<String, String> files) throws Exception {
        Fixtures.write(dir, "schema.graphqls", "type Query { ping: String! }");
        Fixtures.write(dir, "ops/ops.graphql", "query Ping { ping }");
        Path spiDir = dir.resolve("spi");
        Fixtures.write(spiDir, "META-INF/services/" + ClientEmitter.class.getName(), StubEmitter.class.getName() + "\n");
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        StubEmitter.files = files;
        try (URLClassLoader loader = new URLClassLoader(new URL[] {spiDir.toUri().toURL()}, previous)) {
            Thread.currentThread().setContextClassLoader(loader);
            ClientGenerator.generate(new ClientGeneratorConfig(
                List.of(dir.resolve("schema.graphqls")), List.of(dir.resolve("ops")),
                dir.resolve("out"), "example.client", false, Map.of(), dir,
                NullabilityMode.JSPECIFY, false, "stub"
            ));
        } finally {
            StubEmitter.files = Map.of();
            Thread.currentThread().setContextClassLoader(previous);
        }
    }

    private static List<String> componentNames(Class<?> record) {
        return Arrays.stream(record.getRecordComponents()).map(RecordComponent::getName).toList();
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
