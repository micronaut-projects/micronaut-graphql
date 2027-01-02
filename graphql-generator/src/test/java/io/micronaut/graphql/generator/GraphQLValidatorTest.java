package io.micronaut.graphql.generator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GraphQLValidatorTest {

    @TempDir
    Path dir;

    @Test
    void validSchemaAndOperations() {
        Fixtures.write(dir, "schema/schema.graphqls", Fixtures.SCHEMA);
        Fixtures.write(dir, "ops/book.graphql", "query GetBook($id: ID!) { book(id: $id) { ...BookFields } }");
        Fixtures.write(dir, "ops/fragments.graphql", "fragment BookFields on Book { id title }");

        GraphQLValidator.Result result = GraphQLValidator.validate(List.of(dir.resolve("schema")), List.of(dir.resolve("ops")), dir);

        assertTrue(result.isValid(), result.toReport());
        assertEquals(1, result.schemaFiles().size());
        assertEquals(2, result.operationFiles().size());
    }

    @Test
    void operationsAreValidatedAgainstTheClientSchema() {
        Fixtures.write(dir, "schema/schema.graphqls", Fixtures.SCHEMA);
        Fixtures.write(dir, "remote/weather.graphqls", "type Query { weather(city: String!): Weather }\ntype Weather { temperature: Float }");
        Fixtures.write(dir, "ops/weather.graphql", "query Weather { weather(city: \"Paris\") { temperature } }");
        List<Path> schema = List.of(dir.resolve("schema"));
        List<Path> remote = List.of(dir.resolve("remote"));
        List<Path> ops = List.of(dir.resolve("ops"));

        GraphQLValidator.Result result = GraphQLValidator.validate(schema, remote, ops, dir);
        assertTrue(result.isValid(), result.toReport());
        assertEquals(2, result.schemaFiles().size());
        assertEquals(1, result.operationFiles().size());

        // without client schema files, or with the same ones, the operations target the schema
        assertTrue(GraphQLValidator.validate(schema, List.of(), ops, dir).toReport().contains("ops/weather.graphql:1:17: Validation error (FieldUndefined@[weather])"));
        assertFalse(GraphQLValidator.validate(schema, schema, ops, dir).isValid());
        // the schema is still validated on its own, and may be missing
        Fixtures.write(dir, "schema/schema.graphqls", "type Query { broken: Nope }");
        assertTrue(GraphQLValidator.validate(schema, remote, ops, dir).toReport().contains("schema/schema.graphqls"));
        assertTrue(GraphQLValidator.validate(List.of(dir.resolve("missing")), remote, ops, dir).isValid());
    }

    @Test
    void eachSchemaSourceNeedsAnSdlFile() {
        Fixtures.write(dir, "schema/schema.graphqls", Fixtures.SCHEMA);
        Fixtures.write(dir, "remote/weather.graphqls", "type Query { weather(city: String!): Float }");
        Fixtures.write(dir, "docs/readme.txt", "no SDL");
        Fixtures.write(dir, "ops/weather.graphql", "query Weather { weather(city: \"Paris\") }");
        Path schema = dir.resolve("schema");
        Path remote = dir.resolve("remote/weather.graphqls");
        Path mistyped = dir.resolve("remote/wether-types.graphqls");
        Path docs = dir.resolve("docs");
        List<Path> ops = List.of(dir.resolve("ops"));

        // the client schema: a mistyped file, or a directory without SDL files, next to a valid file
        GraphQLValidator.Result result = GraphQLValidator.validate(List.of(schema), List.of(remote, mistyped, docs), ops, dir);
        assertEquals(List.of("No GraphQL schema files found in [" + mistyped + ", " + docs + "]"),
            result.problems().stream().map(Problem::format).toList());

        // also when the files that exist are those of the schema
        result = GraphQLValidator.validate(List.of(remote), List.of(remote, mistyped), ops, dir);
        assertEquals(List.of("No GraphQL schema files found in [" + mistyped + "]"),
            result.problems().stream().map(Problem::format).toList());

        // reported once when both have the same sources, as in a Gradle build by default
        result = GraphQLValidator.validate(List.of(remote, mistyped), List.of(remote, mistyped), ops, dir);
        assertEquals(List.of("No GraphQL schema files found in [" + mistyped + "]"),
            result.problems().stream().map(Problem::format).toList());
    }

    @Test
    void schemaSplitAcrossFilesWithExtensions() {
        Fixtures.write(dir, "schema/a.graphqls", "type Query { hello: String }");
        Fixtures.write(dir, "schema/b.graphqls", "extend type Query { bye: String }");

        GraphQLValidator.Result result = GraphQLValidator.validate(List.of(dir.resolve("schema")), List.of(), dir);

        assertTrue(result.isValid(), result.toReport());
    }

    @Test
    void syntaxErrorsReportFileLineAndColumn() {
        Fixtures.write(dir, "schema/good.graphqls", "type Query { hello: String }");
        Fixtures.write(dir, "schema/bad.graphqls", "type Book {\n  id: ID!\n  title String\n}\n");

        GraphQLValidator.Result result = GraphQLValidator.validate(List.of(dir.resolve("schema")), List.of(), dir);

        assertFalse(result.isValid());
        assertEquals(1, result.problems().size(), result.toReport());
        Problem problem = result.problems().get(0);
        assertEquals("schema/bad.graphqls", problem.file());
        assertEquals(3, problem.line());
        assertTrue(problem.column() > 0);
        assertTrue(problem.format().startsWith("schema/bad.graphqls:3:"), problem.format());
    }

    @Test
    void reportsAllSchemaErrors() {
        Fixtures.write(dir, "schema/a.graphqls", "type Query { book: Book, author: Writer }\ntype Book { id: ID }");
        Fixtures.write(dir, "schema/b.graphqls", "type Book { title: String }");

        GraphQLValidator.Result result = GraphQLValidator.validate(List.of(dir.resolve("schema")), List.of(), dir);

        assertFalse(result.isValid());
        String report = result.toReport();
        assertEquals(1, result.problems().size(), report);
        assertEquals("schema/b.graphqls:1:1: The type 'Book' is already defined at schema/a.graphqls:2:1", result.problems().get(0).format());
    }

    @Test
    void unknownTypeIsReported() {
        Fixtures.write(dir, "schema/a.graphqls", "type Query {\n  author: Writer\n}");

        GraphQLValidator.Result result = GraphQLValidator.validate(List.of(dir.resolve("schema")), List.of(), dir);

        assertFalse(result.isValid());
        Problem problem = result.problems().get(0);
        assertEquals("schema/a.graphqls", problem.file(), result.toReport());
        assertEquals(1, problem.line(), result.toReport());
        assertTrue(problem.message().contains("Writer"), problem.message());
    }

    @Test
    void invalidOperationsReportFileLineAndColumn() {
        Fixtures.write(dir, "schema/schema.graphqls", Fixtures.SCHEMA);
        Fixtures.write(dir, "ops/a.graphql", "query A {\n  book(id: \"1\") {\n    isbn\n  }\n}\n");
        Fixtures.write(dir, "ops/b.graphql", "query B { books(first: \"x\") { id } }");
        Fixtures.write(dir, "ops/c.graphql", "query C { book( }");

        GraphQLValidator.Result result = GraphQLValidator.validate(List.of(dir.resolve("schema")), List.of(dir.resolve("ops")), dir);

        assertFalse(result.isValid());
        // the syntax error stops the validation of the operations
        assertEquals(1, result.problems().size(), result.toReport());
        assertTrue(result.problems().get(0).format().startsWith("ops/c.graphql:1:"), result.toReport());

        Fixtures.write(dir, "ops/c.graphql", "query C { book(id: 1) { id } }");
        result = GraphQLValidator.validate(List.of(dir.resolve("schema")), List.of(dir.resolve("ops")), dir);
        assertEquals(2, result.problems().size(), result.toReport());
        Problem isbn = result.problems().stream().filter(p -> p.message().contains("isbn")).findFirst().orElseThrow();
        assertEquals("ops/a.graphql", isbn.file());
        assertEquals(3, isbn.line());
        assertEquals(5, isbn.column());
        assertTrue(result.problems().stream().anyMatch(p -> "ops/b.graphql".equals(p.file())), result.toReport());
    }

    @Test
    void missingSchemaFilesIsAProblem() {
        GraphQLValidator.Result result = GraphQLValidator.validate(List.of(dir.resolve("missing")), List.of(), dir);

        assertFalse(result.isValid());
        assertTrue(result.problems().get(0).message().contains("No GraphQL schema files"));
    }
}
