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

    private SchemaDiffReport diff(String baseline, String current) {
        Path baselineFile = Fixtures.write(dir, "baseline.graphqls", baseline);
        Path currentFile = Fixtures.write(dir, "current/schema.graphqls", current);
        return SchemaDiffer.diff(baselineFile, List.of(currentFile), dir);
    }
}
