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

    private static final String LIBRARY = """
        type Query { search: [Item!]!, named: Named, book: Book }
        interface Named { name: String, owner: Named }
        union Item = Book | Author | Shop
        type Book { id: ID!, pages: Int!, title: String, owner: Author! }
        type Author implements Named { id: ID!, name: String!, owner: Author }
        type Shop implements Named { name: String @deprecated(reason: "Use title"), owner: Shop!, title: String! }
        """;

    @Test
    void aSelectionOnAUnionTellsTheComponentsOfEachObjectType() throws Exception {
        ClientModel model = lower(LIBRARY, """
            query Search($short: Boolean!) {
              search {
                ... on Named { name }
                __typename
                ... on Book { id pages @skip(if: $short) }
                ...AuthorId
                ... on Shop { text: title }
              }
            }
            fragment AuthorId on Author { id }
            """);

        RecordModel search = nested(model.operations().getFirst(), "Search");
        assertEquals(List.of("String? name", "String __typename", "String? id", "Integer? pages", "String? text"),
            describe(search.components()));
        assertEquals(Map.of(
            "Book", List.of("String __typename", "String id", "Integer? pages"),
            "Author", List.of("String name", "String __typename", "String id"),
            "Shop", List.of("String? name", "String __typename", "String text")), possibleTypes(search));
        assertEquals("Use title", search.possibleTypes().getLast().components().getFirst().deprecationReason());
    }

    @Test
    void aSelectionOnAnInterfaceTellsItsObjectTypesAndOneOnAnObjectDoesNot() throws Exception {
        RecordModel query = lower(LIBRARY, "query All { named { name owner { ... on Shop { title } } } book { owner { id } } }")
            .operations().getFirst();

        RecordModel named = nested(query, "Named");
        assertEquals(Map.of("Author", List.of("String name", "Owner? owner"), "Shop", List.of("String? name", "Owner owner")),
            possibleTypes(named));
        assertEquals(Map.of("Author", List.of(), "Shop", List.of("String title")), possibleTypes(nested(named, "Owner")));
        assertEquals(List.of(), query.possibleTypes());
        assertEquals(List.of(), nested(query, "Book").possibleTypes());
        assertEquals(List.of(), nested(nested(query, "Book"), "Owner").possibleTypes());
    }

    @Test
    void theSelectionsOfOneFieldInTwoFragmentsAreToldApartByObjectType() throws Exception {
        RecordModel query = lower(LIBRARY, "query Owners { search { ... on Book { owner { id } } ... on Shop { owner { title } } } }")
            .operations().getFirst();

        RecordModel owner = nested(nested(query, "Search"), "Owner");
        assertEquals(Map.of("Author", List.of("String id"), "Shop", List.of("String title")), possibleTypes(owner));
    }

    @Test
    void aNestedSelectionTellsOnlyTheTypesThatTheObjectsAroundItReturn() throws Exception {
        RecordModel query = lower(LIBRARY, """
            query Owners {
              book { owner { ... on Named { owner { __typename } } } }
              named { ... on Author { ...Owned } ... on Item { ... on Named { again: owner { __typename } } } }
              search { ... on Shop { ...Owned } ... on Named { ... on Author { any: owner { __typename } } } }
              alias: named { ...Owned }
            }
            fragment Owned on Named { owner { ...Deeper } }
            fragment Deeper on Named { __typename owner { name } }
            """).operations().getFirst();

        List<String> author = List.of("String __typename");
        assertEquals(Map.of("Author", author), possibleTypes(nested(nested(nested(query, "Book"), "Owner"), "Owner2")));
        RecordModel named = nested(query, "Named");
        assertEquals(Map.of("Author", List.of("String __typename", "Owner2? owner")), possibleTypes(nested(named, "Owner")));
        assertEquals(Map.of("Author", List.of("String name")), possibleTypes(nested(nested(named, "Owner"), "Owner2")));
        assertEquals(Map.of("Author", author, "Shop", author), possibleTypes(nested(named, "Again")));
        RecordModel search = nested(query, "Search");
        assertEquals(Map.of("Shop", List.of("String __typename", "Owner2 owner")), possibleTypes(nested(search, "Owner")));
        assertEquals(List.of(), nested(search, "Any").possibleTypes());
        assertEquals(Map.of("Author", List.of("String name"), "Shop", List.of("String? name")),
            possibleTypes(nested(nested(nested(query, "Alias"), "Owner"), "Owner2")));
    }

    @Test
    void aSelectionThatNoObjectGetsToHasNoPossibleTypes() throws Exception {
        RecordModel query = lower(LIBRARY + "interface Empty { next: Empty }\nextend type Query { empty: Empty }", """
            query Nothing { empty { next { __typename } } named { ... on Author { ... on Named { ... on Shop { ... on Named { owner { name } } } } } } }
            """).operations().getFirst();

        assertEquals(List.of(), nested(query, "Empty").possibleTypes());
        assertEquals(List.of(), nested(nested(query, "Empty"), "Next").possibleTypes());
        RecordModel named = nested(query, "Named");
        assertEquals(Map.of("Author", List.of(), "Shop", List.of()), possibleTypes(named));
        assertEquals(List.of(), nested(named, "Owner").possibleTypes());
    }

    private static final String DATES = """
        type Query { any: [Any!]!, dated: Dated }
        type Mutation { any: Any }
        type Subscription { any: Any }
        scalar Date
        union Any = Book | Shop
        interface Dated { created: Date }
        type Book implements Dated { created: Date, published: Date!, sold: [Date!]!, first: Person }
        type Shop implements Dated { created: Date, opened: Date!, visited: [Date!]!, second: Person }
        type Person implements Life { born: Date!, died: Date!, start: Date!, end: Date }
        interface Life { start: Date, end: Date }
        """;
    private static final Map<String, String> DATE_TYPES = Map.of("Date", "java.lang.String", "Book.published", "java.time.Instant",
        "Shop.opened", "java.time.LocalDate", "Book.sold", "long", "Shop.visited", "int", "Book.created", "java.time.Instant",
        "Person.born", "java.time.LocalDate");

    @Test
    void differentFieldsWithOneKeyHaveTheirOwnJavaTypesInAnyOrder() throws Exception {
        String book = " ... on Book { date: published dates: sold created } ";
        String shop = " ...ShopDates ";
        for (String operation : List.of("query", "mutation", "subscription")) {
            for (String selection : List.of(book + shop, shop + book)) {
                RecordModel any = nested(lower(DATES, operation + " Dates { any {" + selection + "} }"
                    + " fragment ShopDates on Shop { date: opened dates: visited created }", DATE_TYPES).operations().getFirst(), "Any");

                assertEquals(List.of("Instant? date", "[Long]? dates", "Instant? created"), describe(any.components()));
                assertEquals(Map.of("Book", List.of("Instant date", "[Long] dates", "Instant? created"),
                    "Shop", List.of("LocalDate date", "[Integer] dates", "String? created")), possibleTypes(any));
            }
        }
    }

    @Test
    void theFieldOfAnObjectHasItsOwnJavaTypeAlsoInAFragmentOnAnInterface() throws Exception {
        for (String selection : List.of("created ... on Shop { opened }", "... on Shop { opened } ... on Dated { created }")) {
            RecordModel dated = nested(lower(DATES, "query Dates { dated { " + selection + " } }", DATE_TYPES).operations().getFirst(), "Dated");

            assertTrue(describe(dated.components()).contains("String? created"));
            assertTrue(possibleTypes(dated).get("Book").contains("Instant? created"));
            assertTrue(possibleTypes(dated).get("Shop").contains("String? created"));
        }
        RecordModel book = nested(lower(DATES, "query Dates { dated { ... on Book { ... on Dated { created } } } }", DATE_TYPES)
            .operations().getFirst(), "Dated");
        assertEquals(Map.of("Book", List.of("Instant? created"), "Shop", List.of()), possibleTypes(book));
    }

    @Test
    void anObjectTypeWithoutAMappingHasThatOfTheFirstInterfaceByNameInAnyOrder() throws Exception {
        String schema = """
            type Query { priced: Priced }
            interface Priced { price: Money }
            interface Costed { price: Money }
            type Item implements Priced & Costed { price: Money }
            type Gift implements Priced { price: Money }
            scalar Money
            """;
        Map<String, String> scalars = Map.of("Priced.price", "java.math.BigDecimal", "Costed.price", "java.lang.Long");
        for (String selection : List.of("price ... on Costed { price }", "... on Costed { price } price")) {
            RecordModel priced = nested(lower(schema, "query Get { priced { " + selection + " } }", scalars).operations().getFirst(), "Priced");

            assertEquals(Map.of("Item", List.of("Long? price"), "Gift", List.of("BigDecimal? price")), possibleTypes(priced));
        }
    }

    @Test
    void anObjectTypeWithoutAMappingDoesNotFailTheGenerationOfAMergedRecordThatHasOne() throws Exception {
        RecordModel any = nested(lower(DATES, "query Dates { any { ... on Book { date: published } ... on Shop { date: opened } } }",
            Map.of("Book.published", "java.time.Instant"), true).operations().getFirst(), "Any");

        assertEquals(List.of("Instant? date"), describe(any.components()));
        assertEquals(Map.of("Book", List.of("Instant date"), "Shop", List.of("Object date")), possibleTypes(any));
    }

    @Test
    void differentFieldsOfAPossibleTypeBelowOneKeyShareAType() throws Exception {
        String schema = """
            type Query { any: Any }
            union Any = Book | Shop
            type Book { first: Life }
            type Shop { second: Life }
            interface Life { start: Date, end: Date }
            type Person implements Life { start: Date, end: Date }
            type Tree implements Life { start: Date, end: Date }
            scalar Date
            """;
        Map<String, String> scalars = Map.of("Date", "java.lang.String", "Person.start", "java.time.Instant");
        String book = " ... on Book { who: first { at: start } } ";
        String shop = " ... on Shop { who: second { at: end } } ";
        for (String selection : List.of(book + shop, shop + book)) {
            RecordModel who = nested(nested(lower(schema, "query At { any {" + selection + "} }", scalars).operations().getFirst(), "Any"), "Who");

            assertEquals(Map.of("Person", List.of("Object? at"), "Tree", List.of("String? at")), possibleTypes(who));
        }
    }

    @Test
    void theRecordOfOneObjectTypeHasNoPossibleTypesAlsoWithDifferentFieldsBelowOneKey() throws Exception {
        String book = " ... on Book { who: first { date: born ... on Life { at: start } } } ";
        String shop = " ... on Shop { who: second { date: died ... on Life { at: end } } } ";
        for (String selection : List.of(book + shop, shop + book)) {
            RecordModel who = nested(nested(lower(DATES, "query Dates { any {" + selection + "} }", DATE_TYPES)
                .operations().getFirst(), "Any"), "Who");

            assertEquals(List.of("LocalDate date", "String? at"), describe(who.components()));
            assertEquals(List.of(), who.possibleTypes());
        }
    }

    @Test
    void aFieldIsNonNullOnlyIfAllThatHaveItsKeyAre() throws Exception {
        String schema = """
            type Query { any: Any }
            union Any = Book | Shop
            type Book { first: Life }
            type Shop { second: Life }
            interface Life { start: [Int], end: [Int] }
            type Person implements Life { start: [Int!]!, end: [Int] }
            type Tree implements Life { start: [Int!]!, end: [Int]! }
            """;
        String book = " ... on Book { who: first { at: start } } ";
        String shop = " ... on Shop { who: second { at: end } } ";
        for (String selection : List.of(book + shop, shop + book)) {
            RecordModel who = nested(nested(lower(schema, "query At { any {" + selection + "} }").operations().getFirst(), "Any"), "Who");

            assertEquals(Map.of("Person", List.of("[Integer?]? at"), "Tree", List.of("[Integer?] at")), possibleTypes(who));
        }
    }

    @Test
    void anInterfaceThatImplementsAnotherNarrowsTheObjectTypes() throws Exception {
        RecordModel query = lower("""
            type Query { node: Node }
            interface Node { id: ID, next: Node }
            interface Named implements Node { id: ID, next: Named, name: String }
            type Author implements Named & Node { id: ID!, next: Author, name: String }
            type Shop implements Named & Node { id: ID, next: Named, name: String! }
            type Page implements Node { id: ID, next: Page }
            """, "query Nodes { node { id ... on Named { name next { ... on Node { id } } } other: next { id } } }").operations().getFirst();

        RecordModel node = nested(query, "Node");
        assertEquals(Map.of("Author", List.of("String id", "String? name", "Next? next", "Other? other"),
            "Shop", List.of("String? id", "String name", "Next? next", "Other? other"),
            "Page", List.of("String? id", "Other? other")), possibleTypes(node));
        assertEquals(Map.of("Author", List.of("String id"), "Shop", List.of("String? id")), possibleTypes(nested(node, "Next")));
        assertEquals(Map.of("Author", List.of("String id"), "Shop", List.of("String? id"), "Page", List.of("String? id")),
            possibleTypes(nested(node, "Other")));
    }

    @Test
    void anEmitterWritesASealedInterfaceWithARecordPerObjectType() throws Exception {
        ClientModel model = lower(LIBRARY, """
            query Search {
              search {
                ... on Named { name owner { __typename name ... on Shop { title } } }
                ... on Book { pages author: owner { id } }
              }
            }
            """);
        new SealedResultsEmitter().emit(model).forEach((name, content) -> Fixtures.write(dir, "sealed/example/client/" + name, content));

        assertEquals(List.of(), Fixtures.compile(dir.resolve("sealed"), dir.resolve("classes")));
        try (URLClassLoader loader = new URLClassLoader(new URL[] {dir.resolve("classes").toUri().toURL()})) {
            String search = "example.client.SearchQuery$Search";
            assertTrue(loader.loadClass(search).isSealed());
            // the record of the selection "author" has the name Author already
            assertEquals(List.of("Book[pages, author]", "Author2[name, owner]", "Shop[name, owner]"), members(loader.loadClass(search)));
            assertEquals(List.of("Author[__typename, name]", "Shop[__typename, name, title]"), members(loader.loadClass(search + "$Owner")));
            assertTrue(loader.loadClass(search + "$Author").isRecord());
        }
    }

    private static List<String> members(Class<?> sealed) {
        return Arrays.stream(sealed.getPermittedSubclasses()).map(member -> member.getSimpleName()
            + Arrays.stream(member.getRecordComponents()).map(component -> component.getName()).toList()).toList();
    }

    private static Map<String, List<String>> possibleTypes(RecordModel record) {
        return record.possibleTypes().stream().collect(toMap(ClientModel.PossibleTypeModel::graphQLName, type -> describe(type.components())));
    }

    private static List<String> describe(List<ComponentModel> components) {
        return components.stream().map(component -> describe(component.type()) + " " + component.graphQLName()).toList();
    }

    private static String describe(ClientModel.TypeRef type) {
        return switch (type) {
            case ClientModel.TypeRef.Primitive primitive -> primitive.name();
            case ClientModel.TypeRef.ClassRef ref -> ref.qualifiedName().replaceAll(".*[.$]", "") + (ref.nullable() ? "?" : "");
            case ClientModel.TypeRef.ListRef ref -> "[" + describe(ref.element()) + "]" + (ref.nullable() ? "?" : "");
        };
    }

    private static RecordModel nested(RecordModel record, String name) {
        return record.nested().stream().filter(nested -> nested.name().equals(name)).findFirst().orElseThrow();
    }

    private static <T> Map<String, T> byName(RecordModel record, Function<ComponentModel, T> value) {
        return record.components().stream().collect(toMap(ComponentModel::graphQLName, value));
    }

    private ClientModel lower(String schema, String operations) throws Exception {
        return lower(schema, operations, Map.of());
    }

    private ClientModel lower(String schema, String operations, Map<String, String> scalars) throws Exception {
        return lower(schema, operations, scalars, false);
    }

    private ClientModel lower(String schema, String operations, Map<String, String> scalars, boolean failOnUnmappedScalars) throws Exception {
        Fixtures.write(dir, "schema.graphqls", schema);
        Fixtures.write(dir, "ops/ops.graphql", operations);
        Fixtures.write(dir, "spi/META-INF/services/" + ClientEmitter.class.getName(), ModelEmitter.class.getName() + "\n");
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {dir.resolve("spi").toUri().toURL()}, previous)) {
            Thread.currentThread().setContextClassLoader(loader);
            ClientGenerator.generate(new ClientGeneratorConfig(List.of(dir.resolve("schema.graphqls")), List.of(dir.resolve("ops")),
                dir.resolve("out"), "example.client", false, scalars, dir, NullabilityMode.JSPECIFY, failOnUnmappedScalars, "model"));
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
