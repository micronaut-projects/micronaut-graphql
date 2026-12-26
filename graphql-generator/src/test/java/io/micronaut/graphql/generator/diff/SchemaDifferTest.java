package io.micronaut.graphql.generator.diff;

import io.micronaut.graphql.generator.Fixtures;
import io.micronaut.graphql.generator.SchemaLoader;
import graphql.schema.GraphQLSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SchemaDifferTest {

    private static final String BASE = """
        type Query {
          book(id: ID!): Book
          books(genre: Genre, first: Int): [Book!]!
          legacy: String
          count: Int!
        }
        type Book { id: ID!, title: String!, genre: Genre, isbn: String }
        enum Genre { FICTION SCIENCE HISTORY }
        input BookInput { title: String!, genre: Genre }
        type Mutation { addBook(input: BookInput!): Book }
        """;

    @TempDir
    Path dir;

    @Test
    void identicalSchemasHaveNoChanges() {
        SchemaDiffReport report = diff(BASE, BASE);

        assertTrue(report.changes().isEmpty(), report.toText());
        assertFalse(report.hasBreakingChanges());
    }

    @Test
    void classifiesChanges() {
        String current = """
            type Query {
              book(id: ID!, lang: String!): Book
              books(genre: Genre): [Book!]!
              count: Int
              extra: Int
            }
            type Book { id: ID!, title: String!, genre: Genre, isbn: Int }
            enum Genre { FICTION SCIENCE POETRY }
            input BookInput { title: String!, genre: Genre!, pages: Int! }
            type Mutation { addBook(input: BookInput!): Book }
            """;

        SchemaDiffReport report = diff(BASE, current);

        assertTrue(report.hasBreakingChanges());
        List<String> breaking = report.changes(ChangeSeverity.BREAKING).stream().map(SchemaChange::coordinate).toList();
        assertTrue(breaking.contains("Query.legacy"), report.toText());
        assertTrue(breaking.contains("Query.count"), report.toText());
        assertTrue(breaking.contains("Query.book"), report.toText());
        assertTrue(breaking.contains("Query.books"), report.toText());
        assertTrue(breaking.contains("Book.isbn"), report.toText());
        assertTrue(breaking.contains("Genre"), report.toText());
        assertTrue(breaking.contains("BookInput.genre"), report.toText());
        assertTrue(breaking.contains("BookInput.pages"), report.toText());
        assertTrue(report.toText().contains("'first'"), "names the removed argument: " + report.toText());
        assertEquals(List.of("Genre"), report.changes(ChangeSeverity.DANGEROUS).stream().map(SchemaChange::coordinate).toList(), report.toText());
        assertEquals(List.of("Query.extra"), report.changes(ChangeSeverity.SAFE).stream().map(SchemaChange::coordinate).toList(), report.toText());
    }

    @Test
    void tighteningOutputsAndLooseningInputsIsSafe() {
        String current = BASE
            .replace("count: Int!", "count: Int!\n  newField: String")
            .replace("isbn: String", "isbn: String!")
            .replace("input BookInput { title: String!", "input BookInput { title: String");

        SchemaDiffReport report = diff(BASE, current);

        assertFalse(report.hasBreakingChanges(), report.toText());
    }

    @Test
    void reportsAreStableTextAndJson() {
        String current = BASE.replace("legacy: String\n", "");

        SchemaDiffReport report = diff(BASE, current);

        assertEquals(report.toText(), diff(BASE, current).toText());
        assertTrue(report.toText().contains("1 breaking, 0 dangerous, 0 safe"), report.toText());
        assertTrue(report.toText().contains("[MISSING] Query.legacy"), report.toText());
        String json = report.toJson();
        assertTrue(json.contains("\"breaking\": 1"), json);
        assertTrue(json.contains("{\"severity\": \"BREAKING\", \"category\": \"MISSING\", \"type\": \"Query\", \"member\": \"legacy\""), json);
    }

    @Test
    void removingEverySchemaFileRemovesTheWholeApi() {
        Path baselineFile = Fixtures.write(dir, "baseline.graphqls", BASE);
        Path empty = dir.resolve("current");

        SchemaDiffReport report = SchemaDiffer.diff(baselineFile, List.of(empty), dir);

        assertTrue(report.hasBreakingChanges(), report.toText());
        assertEquals(List.of("Book", "BookInput", "Genre", "Mutation", "Query"),
            report.changes(ChangeSeverity.BREAKING).stream().map(SchemaChange::coordinate).toList(), report.toText());
        assertTrue(report.toText().contains("5 breaking, 0 dangerous, 0 safe"), report.toText());
        assertTrue(report.toText().contains("[MISSING] Query: The new API has no schema files, so it is missing the type 'Query'"), report.toText());
    }

    @Test
    void baselineIsSortedAndRoundTrips() {
        Path schema = Fixtures.write(dir, "a.graphqls", "type Query { b: B, a: String }\ntype B { z: Int, y: Int }\n");
        GraphQLSchema loaded = SchemaLoader.loadOrFail(List.of(schema), dir);
        Path baseline = dir.resolve("graphql/baseline.graphqls");

        SchemaBaseline.write(loaded, baseline);

        String printed = Fixtures.read(baseline);
        assertTrue(printed.indexOf("type B") < printed.indexOf("type Query"), printed);
        SchemaDiffReport report = SchemaDiffer.diff(baseline, List.of(schema), dir);
        assertTrue(report.changes().isEmpty(), report.toText());
        assertEquals("graphql/baseline.graphqls", report.baseline());
    }

    @Test
    void removingWhatOnlyAnInterfaceLeadsToIsBreaking() {
        String base = """
            type Query { node(id: ID!): Node }
            interface Node { id: ID! }
            type Book implements Node { id: ID!, title: String!, sold: Sellable }
            type Author implements Node { id: ID!, name: String! }
            interface Sellable { price: Int }
            type Ticket implements Sellable { price: Int, seat: String }
            type Unused { id: ID! }
            """;

        SchemaDiffReport field = diff(base, base.replace(" title: String!,", ""));
        assertEquals(List.of("Book.title"), coordinates(field, ChangeSeverity.BREAKING), field.toText());

        SchemaDiffReport type = diff(base, base.replace("type Author implements Node { id: ID!, name: String! }\n", ""));
        assertEquals(List.of("Author"), coordinates(type, ChangeSeverity.BREAKING), type.toText());

        SchemaDiffReport implementsNode = diff(base, base.replace("Author implements Node", "Author"));
        assertEquals(List.of("Author"), coordinates(implementsNode, ChangeSeverity.BREAKING), implementsNode.toText());

        SchemaDiffReport nested = diff(base, base.replace(", seat: String", ""));
        assertEquals(List.of("Ticket.seat"), coordinates(nested, ChangeSeverity.BREAKING), nested.toText());

        SchemaDiffReport unreachable = diff(base, base.replace("type Unused { id: ID! }\n", ""));
        assertTrue(unreachable.changes().isEmpty(), unreachable.toText());
        assertTrue(diff(base, base).changes().isEmpty());
    }

    @Test
    void anImplementationThatNoOperationReturnsIsNotCompared() {
        String base = """
            type Query { book: Book }
            interface Node { id: ID! }
            type Book implements Node { id: ID! }
            type Author implements Node { id: ID!, name: String! }
            """;

        SchemaDiffReport report = diff(base, base.replace(", name: String!", ""));

        assertTrue(report.changes().isEmpty(), report.toText());
    }

    @Test
    void removingTheDefaultOfARequiredInputIsBreaking() {
        String base = """
            type Query { books(first: Int! = 10, after: Int = 1, filter: Filter): Int }
            input Filter { pages: Int! = 10, year: Int = 2000 }
            """;

        SchemaDiffReport argument = diff(base, base.replace("first: Int! = 10", "first: Int!"));
        assertEquals(List.of("Query.books"), coordinates(argument, ChangeSeverity.BREAKING), argument.toText());
        assertTrue(argument.toText().contains("'first'"), argument.toText());
        assertEquals(1, argument.changes().size(), argument.toText());

        SchemaDiffReport field = diff(base, base.replace("pages: Int! = 10", "pages: Int!"));
        assertEquals(List.of("Filter.pages"), coordinates(field, ChangeSeverity.BREAKING), field.toText());
        assertEquals(1, field.changes().size(), field.toText());

        SchemaDiffReport optional = diff(base, base.replace("after: Int = 1", "after: Int").replace("year: Int = 2000", "year: Int = 1900"));
        assertEquals(List.of("Filter.year", "Query.books"), coordinates(optional, ChangeSeverity.DANGEROUS), optional.toText());
        assertFalse(optional.hasBreakingChanges(), optional.toText());
    }

    @Test
    void addingARequiredInputWithADefaultIsSafe() {
        String base = """
            type Query { books(after: Int, filter: Filter): Int }
            input Filter { year: Int }
            """;

        SchemaDiffReport report = diff(base, base.replace("after: Int", "after: Int, first: Int! = 10")
            .replace("year: Int", "year: Int, pages: Int! = 10"));

        assertEquals(List.of("Filter.pages", "Query.books"), coordinates(report, ChangeSeverity.SAFE), report.toText());
        assertEquals(2, report.changes().size(), report.toText());
        SchemaDiffReport stricter = diff(base, base.replace("after: Int", "after: Int! = 10").replace("year: Int", "year: Int! = 10"));
        assertTrue(coordinates(stricter, ChangeSeverity.BREAKING).containsAll(List.of("Filter.year", "Query.books")),
            "an explicit null was accepted before: " + stricter.toText());
    }

    @Test
    void makingAnInputObjectOneOfIsBreaking() {
        String base = """
            type Query { book(by: BookBy!): Int }
            input BookBy { id: ID, isbn: String }
            """;
        String oneOf = base.replace("input BookBy", "input BookBy @oneOf");

        SchemaDiffReport report = diff(base, oneOf);

        assertEquals(List.of("BookBy"), coordinates(report, ChangeSeverity.BREAKING), report.toText());
        assertFalse(diff(oneOf, base).hasBreakingChanges());
        Path schema = Fixtures.write(dir, "one-of.graphqls", oneOf);
        Path baseline = dir.resolve("one-of-baseline.graphqls");
        SchemaBaseline.write(SchemaLoader.loadOrFail(List.of(schema), dir), baseline);
        SchemaDiffReport unchanged = SchemaDiffer.diff(baseline, List.of(schema), dir);
        assertTrue(unchanged.changes().isEmpty(), unchanged.toText());
    }

    @Test
    void anImplementationWhoseFieldIsOfATypeNamedImplementationsIsCompared() {
        String base = """
            type Query { node(id: ID!): Node }
            interface Node { id: ID! }
            type Book implements Node { id: ID!, of: Implementations }
            enum Implementations { ONE, TWO }
            """;

        SchemaDiffReport report = diff(base, base.replace(", TWO", ""));

        assertEquals(List.of("Implementations"), report.changes(ChangeSeverity.BREAKING).stream().map(SchemaChange::typeName).toList(), report.toText());
        assertEquals(1, report.changes().size(), report.toText());
    }

    private static List<String> coordinates(SchemaDiffReport report, ChangeSeverity severity) {
        return report.changes(severity).stream().map(SchemaChange::coordinate).toList();
    }

    private SchemaDiffReport diff(String baseline, String current) {
        Path baselineFile = Fixtures.write(dir, "baseline.graphqls", baseline);
        Path currentFile = Fixtures.write(dir, "current/schema.graphqls", current);
        return SchemaDiffer.diff(baselineFile, List.of(currentFile), dir);
    }
}
