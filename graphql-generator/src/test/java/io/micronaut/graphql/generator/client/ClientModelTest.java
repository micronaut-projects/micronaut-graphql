package io.micronaut.graphql.generator.client;

import io.micronaut.graphql.generator.Fixtures;
import io.micronaut.graphql.generator.client.ClientModel.ComponentModel;
import io.micronaut.graphql.generator.client.ClientModel.EnumValueModel;
import io.micronaut.graphql.generator.client.ClientModel.RecordModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

import static java.util.stream.Collectors.toMap;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the model tells the {@link ClientEmitter} of another library and the style {@code records} does not show.
 */
class ClientModelTest {

    @TempDir
    Path dir;

    @Test
    void anInputTellsWhetherItIsOneOf() throws Exception {
        ClientModel model = lower("""
            type Query { book(by: BookBy!, page: Page): Book }
            type Book { id: ID! }
            input BookBy @oneOf { id: ID, isbn: String }
            input Page { limit: Int = 10 }
            """, "query GetBook($by: BookBy!, $page: Page) { book(by: $by, page: $page) { id } }");

        assertEquals(Map.of("BookBy", true, "Page", false),
            model.inputs().stream().collect(toMap(RecordModel::name, RecordModel::oneOf)));
        assertEquals(List.of(false, false, false), List.of(model.operations().getFirst().oneOf(),
            nested(model.operations().getFirst(), "Variables").oneOf(), nested(model.operations().getFirst(), "Book").oneOf()));
    }

    @Test
    void anInputFieldAndAVariableTellWhetherTheyHaveADefault() throws Exception {
        ClientModel model = lower("""
            type Query { books(page: Page, first: Int): String }
            input Page { limit: Int = 10, size: Int! = 20, cursor: String = null, after: String, sort: String! }
            """, "query Books($page: Page, $first: Int! = 2, $last: Int = 3, $text: String!) {"
            + " books(page: $page, first: $first) more: books(first: $last) again: books(page: {sort: $text}) }");

        assertEquals(Map.of("limit", true, "size", true, "cursor", true, "after", false, "sort", false),
            byName(model.inputs().getFirst(), ComponentModel::hasDefault));
        assertEquals(Map.of("page", false, "first", true, "last", true, "text", false),
            byName(nested(model.operations().getFirst(), "Variables"), ComponentModel::hasDefault));
        assertEquals(Map.of("books", false, "more", false, "again", false),
            byName(model.operations().getFirst(), ComponentModel::hasDefault));
    }

    @Test
    void fieldsInputFieldsAndEnumValuesTellWhyTheyAreDeprecated() throws Exception {
        ClientModel model = lower("""
            type Query { book(by: BookBy): Book }
            type Book { id: ID! isbn: String @deprecated(reason: "Use id") genre: Genre @deprecated }
            input BookBy { id: ID, isbn: String @deprecated(reason: "Use id") }
            enum Genre { FICTION, NOVEL @deprecated(reason: "Use FICTION") }
            """, "query GetBook($by: BookBy) { book(by: $by) { id isbn genre } }");

        assertEquals(Map.of("id", "-", "isbn", "Use id", "genre", "No longer supported"),
            byName(nested(model.operations().getFirst(), "Book"), ClientModelTest::deprecation));
        assertEquals(Map.of("id", "-", "isbn", "Use id"), byName(model.inputs().getFirst(), ClientModelTest::deprecation));
        assertEquals(Map.of("by", "-"), byName(nested(model.operations().getFirst(), "Variables"), ClientModelTest::deprecation));
        assertEquals(Arrays.asList(null, "Use FICTION"),
            model.enums().getFirst().values().stream().map(EnumValueModel::deprecationReason).toList());
    }

    private static String deprecation(ComponentModel component) {
        return Objects.requireNonNullElse(component.deprecationReason(), "-");
    }

    private static RecordModel nested(RecordModel record, String name) {
        return record.nested().stream().filter(nested -> nested.name().equals(name)).findFirst().orElseThrow();
    }

    private static <T> Map<String, T> byName(RecordModel record, Function<ComponentModel, T> value) {
        return record.components().stream().collect(toMap(ComponentModel::graphQLName, value));
    }

    private ClientModel lower(String schema, String operations) throws Exception {
        Fixtures.write(dir, "schema.graphqls", schema);
        Fixtures.write(dir, "ops/ops.graphql", operations);
        Fixtures.write(dir, "spi/META-INF/services/" + ClientEmitter.class.getName(), ModelEmitter.class.getName() + "\n");
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {dir.resolve("spi").toUri().toURL()}, previous)) {
            Thread.currentThread().setContextClassLoader(loader);
            ClientGenerator.generate(new ClientGeneratorConfig(List.of(dir.resolve("schema.graphqls")), List.of(dir.resolve("ops")),
                dir.resolve("out"), "example.client", false, Map.of(), dir, NullabilityMode.JSPECIFY, false, "model"));
            return ModelEmitter.model;
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }
    }

    public static final class ModelEmitter implements ClientEmitter {
        private static ClientModel model;

        @Override
        public String name() {
            return "model";
        }

        @Override
        public Map<String, String> emit(ClientModel model) {
            ModelEmitter.model = model;
            return Map.of();
        }
    }
}
