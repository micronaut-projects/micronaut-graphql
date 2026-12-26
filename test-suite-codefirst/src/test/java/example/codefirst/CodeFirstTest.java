/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package example.codefirst;

import graphql.ExecutionResult;
import io.micronaut.context.annotation.Property;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.GraphQLExecutor;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.json.JsonMapper;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// each test gets its own catalog, which a mutation changes
@MicronautTest(rebuildContext = true)
@Property(name = "graphql.schema.printer.enabled", value = "true")
class CodeFirstTest {

    @Inject
    @Client("/")
    HttpClient client;

    @Inject
    GraphQLExecutor executor;

    @Inject
    CatalogApi catalog;

    @Test
    void theSchemaIsGeneratedIntoTheBuildOutput() throws IOException {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("META-INF/micronaut/graphql/generated/codefirst/schema.graphqls")) {
            assertNotNull(in);
            String sdl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(sdl.contains("books(genre: Genre): [Book!]!"), sdl);
            assertTrue(sdl.contains("bookPage(first: Int, after: String): BookConnection!"), sdl);
            assertTrue(sdl.contains("union Media = Book | Podcast"), sdl);
            // the Javadoc of the sealed interface describes the union
            assertTrue(sdl.contains("\"A search result: the GraphQL union of its permitted subtypes.\"\nunion Media"), sdl);
        }
        String served = client.toBlocking().retrieve("/graphql/schema");
        assertTrue(served.contains("bookPage(after: String, first: Int): BookConnection!"), served);
        assertTrue(served.contains("scalar Date"), served);
    }

    @Test
    void theGeneratedModuleListsTheObjectTypeOfEachClass() throws ReflectiveOperationException {
        io.micronaut.graphql.binding.GeneratedGraphQLModule module = (io.micronaut.graphql.binding.GeneratedGraphQLModule)
                Class.forName("io.micronaut.graphql.generated.GraphQLSchema_codefirst").getDeclaredConstructor().newInstance();

        List<String> typeNames = List.of(module.typeNames());
        assertTrue(typeNames.contains("example.codefirst.Book=Book"), typeNames::toString);
        assertTrue(typeNames.contains("example.codefirst.Podcast=Podcast"), typeNames::toString);
    }

    @Inject
    graphql.GraphQL graphQL;

    @Test
    void aDirectiveTheModuleDefinesIsAppliedInTheRuntimeSchema() throws IOException {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("META-INF/micronaut/graphql/generated/codefirst/schema.graphqls")) {
            assertNotNull(in);
            String sdl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(sdl.contains("directive @key(fields: String!) repeatable on OBJECT | INTERFACE"), sdl);
        }
        graphql.schema.GraphQLAppliedDirective key = graphQL.getGraphQLSchema().getObjectType("Book").getAppliedDirective("key");

        assertNotNull(key);
        assertEquals("id", key.getArgument("fields").getValue());
    }

    @Test
    void anIterableOrAMapMappedToABuiltInScalarIsOneValue() throws IOException {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("META-INF/micronaut/graphql/generated/codefirst/schema.graphqls")) {
            assertNotNull(in);
            String sdl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(sdl.contains("keywords(words: String!): String!"), sdl);
            assertTrue(sdl.contains("sizes(of: String!): String!"), sdl);
            assertTrue(sdl.contains("reversed(all: [String!]!): [String!]!"), sdl);
            // each field has a description, from the Javadoc of the record
            assertTrue(sdl.matches("(?s).*input EditionInput \\{[^}]* keywords: String\\s[^}]* sizes: String\\s.*"), sdl);
        }

        // the separator and the unit are no elements or entries, so a copy of those would lose them
        assertEquals(Map.of("keywords", "desert;spice", "sizes", "width=12,height=20 cm"),
                data("{ keywords(words: \"desert;spice\") sizes(of: \"width=12,height=20 cm\") }"));
        assertEquals(Map.of("reversed", List.of("c-d", "a;b")), data("{ reversed(all: [\"a;b\", \"c-d\"]) }"));
        assertEquals(Map.of("edition", "; cm"), data("{ edition(input: {keywords: \"a;b\", sizes: \"width=12 cm\"}) }"));
    }

    @Test
    void aBatchedMethodGivesEachObjectAnIterableOrAMapAsOneValue() {
        Map<String, Object> data = data("{ books(genre: SCIENCE_FICTION) { keywords sizes } }");

        assertEquals(List.of(
                Map.of("keywords", "classic|desert", "sizes", "title=4 letters"),
                Map.of("keywords", "pilgrimage", "sizes", "title=8 letters")), data.get("books"));
    }

    @Test
    void anIterableMappedToAScalarIsOneValue() throws IOException {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("META-INF/micronaut/graphql/generated/codefirst/schema.graphqls")) {
            assertNotNull(in);
            String sdl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(sdl.contains("midpoint(from: Point!, to: Point!): Point!"), sdl);
        }
        Map<String, Object> data = data("{ midpoint(from: \"0,0\", to: \"10,20\") }");

        assertEquals(Map.of("midpoint", "5.0,10.0"), data);
    }

    @Test
    void anElementOfAListOfInputValuesIsAValueOrAnExplicitNull() throws IOException {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("META-INF/micronaut/graphql/generated/codefirst/schema.graphqls")) {
            assertNotNull(in);
            String sdl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(sdl.contains("ratings(values: [Int]!): String!"), sdl);
        }

        assertEquals(Map.of("ratings", "4,none,5"), data("{ ratings(values: [4, null, 5]) }"));
    }

    @Test
    void aWildcardHasTheTypeOfItsBound() throws IOException {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("META-INF/micronaut/graphql/generated/codefirst/schema.graphqls")) {
            assertNotNull(in);
            String sdl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(sdl.contains("filtered(filters: [BookFilterInput!]!, except: Genre): [Book!]!"), sdl);
            assertTrue(sdl.contains("input BookFilterInput {\n  genres: [Genre]\n  since: Date\n}"), sdl);
        }

        assertEquals(Map.of("filtered", List.of(Map.of("title", "SPQR", "genre", "HISTORY"), Map.of("title", "Hyperion", "genre", "SCIENCE_FICTION"))),
                data("{ filtered(filters: [{genres: [SCIENCE_FICTION], since: \"1980-01-01\"}, {genres: [HISTORY, FICTION]}], except: FICTION)"
                        + " { title genre } }"));
    }

    @Test
    void aCollectionMappedToAScalarIsTheValueItsCoercerGives() throws IOException {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("META-INF/micronaut/graphql/generated/codefirst/schema.graphqls")) {
            assertNotNull(in);
            String sdl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(sdl.contains("spanLength(span: Span!): String!"), sdl);
            assertTrue(sdl.contains("longest(spans: [Span!]!): Span!"), sdl);
        }

        // the unit is not an element of the span, so a copy of its elements would lose it
        assertEquals(Map.of("spanLength", "3.0 km"), data("{ spanLength(span: \"1..4 km\") }"));
        // a list of spans: each element is the Span its coercer gives
        assertEquals(Map.of("longest", "10.0..15.0 mi"), data("{ longest(spans: [\"1..4 km\", \"10..15 mi\"]) }"));
    }

    @Test
    void aNestedClassIsTheScalarOfItsSimpleName() throws IOException {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("META-INF/micronaut/graphql/generated/codefirst/schema.graphqls")) {
            assertNotNull(in);
            String sdl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(sdl.contains("nextMark(mark: Mark): Mark"), sdl);
            assertTrue(sdl.contains("scalar Mark\n"), sdl);
        }

        // the provider names its scalar with Class.getSimpleName()
        assertEquals(Map.of("nextMark", "B8"), data("{ nextMark(mark: \"B7\") }"));
    }

    @Test
    void aResolverAnswersTheGeneratedPageInfoField() throws IOException {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("META-INF/micronaut/graphql/generated/codefirst/schema.graphqls")) {
            assertNotNull(in);
            String sdl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(1, sdl.split("pageInfo:", -1).length - 1, sdl);
        }
        Map<String, Object> data = data("{ bookPage(first: 1) { pageInfo { hasNextPage } } }");

        assertEquals(Map.of("bookPage", Map.of("pageInfo", Map.of("hasNextPage", true))), data);
        assertEquals(1, catalog.pageInfoResolved());
    }

    @Test
    void resolvesPropertiesFieldMethodsEnumsAndScalars() {
        Map<String, Object> data = data("{ books(genre: SCIENCE_FICTION) { id title genre published sold tags summary } totalSold }");

        assertEquals(List.of(
                Map.of("id", "1", "title", "Dune", "genre", "SCIENCE_FICTION", "published", "1965-08-01",
                        "sold", 20_000_000_000L, "tags", List.of("classic", "desert"), "summary", "Dune (1965)"),
                Map.of("id", "4", "title", "Hyperion", "genre", "SCIENCE_FICTION", "published", "1989-05-26",
                        "sold", 2_000_000, "tags", List.of("pilgrimage"), "summary", "Hyperion (1989)")),
                data.get("books"));
        assertEquals(20_008_000_000L, ((Number) data.get("totalSold")).longValue());
    }

    @Test
    void optionalResultsAndScalarArguments() {
        Map<String, Object> data = data("{ book(id: \"9\") { id } since: publishedSince(date: \"1980-01-01\") { title } }");

        assertNull(data.get("book"));
        assertEquals(List.of(Map.of("title", "SPQR"), Map.of("title", "Hyperion")), data.get("since"));
    }

    @Test
    void anInvalidScalarArgumentIsAValidationError() {
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () -> client.toBlocking().exchange(
                HttpRequest.POST("/graphql", Map.of("query", "{ publishedSince(date: \"yesterday\") { title } }")), String.class));

        assertEquals(422, e.getStatus().getCode());
        assertTrue(e.getResponse().getBody(String.class).orElse("").contains("Expected an ISO-8601 Date"));
    }

    @Test
    void aConnectionPagesWithCursors() {
        Map<String, Object> first = data("{ bookPage(first: 2) { edges { node { title } cursor } pageInfo { hasNextPage hasPreviousPage endCursor } } }");
        Map<?, ?> page = (Map<?, ?>) first.get("bookPage");
        Map<?, ?> pageInfo = (Map<?, ?>) page.get("pageInfo");

        assertEquals(List.of("Dune", "SPQR"), titles(page));
        assertEquals(true, pageInfo.get("hasNextPage"));
        assertEquals(false, pageInfo.get("hasPreviousPage"));

        Map<String, Object> second = data("{ bookPage(first: 2, after: \"" + pageInfo.get("endCursor")
                + "\") { edges { node { title } } pageInfo { hasNextPage hasPreviousPage } } }");
        Map<?, ?> next = (Map<?, ?>) second.get("bookPage");

        assertEquals(List.of("Middlemarch", "Hyperion"), titles(next));
        assertEquals(Map.of("hasNextPage", false, "hasPreviousPage", true), next.get("pageInfo"));

        // a client can change the page size, and resume after any edge
        Map<String, Object> resized = data("{ bookPage(first: 3, after: \"" + pageInfo.get("endCursor") + "\") { edges { node { title } } } }");
        assertEquals(List.of("Middlemarch", "Hyperion"), titles((Map<?, ?>) resized.get("bookPage")));
        Object firstCursor = ((Map<?, ?>) ((List<?>) page.get("edges")).get(0)).get("cursor");
        Map<String, Object> interior = data("{ bookPage(first: 3, after: \"" + firstCursor
                + "\") { edges { node { title } } pageInfo { hasNextPage hasPreviousPage } } }");
        Map<?, ?> fromInterior = (Map<?, ?>) interior.get("bookPage");
        assertEquals(List.of("SPQR", "Middlemarch", "Hyperion"), titles(fromInterior));
        assertEquals(Map.of("hasNextPage", false, "hasPreviousPage", true), fromInterior.get("pageInfo"));
    }

    @Test
    void aSealedInterfaceIsAUnion() {
        Map<String, Object> data = data("{ search(text: \"H\") { __typename ... on Book { title } ... on Podcast { name episodes } } }");

        assertEquals(List.of(
                Map.of("__typename", "Book", "title", "Hyperion"),
                Map.of("__typename", "Podcast", "name", "History Hour", "episodes", 120)), data.get("search"));
    }

    @Test
    void inputTypesAreBuiltFromRecords() {
        Map<String, Object> data = data("mutation { addBook(input: {title: \"Emma\", genre: FICTION, published: \"1815-12-23\"}) { title genre published sold } }");

        assertEquals(Map.of("title", "Emma", "genre", "FICTION", "published", "1815-12-23", "sold", 0), data.get("addBook"));
    }

    @Test
    void anOmittedInputFieldTakesTheDefaultValueOfBindableAndAnExplicitNullStaysNull() throws IOException {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("META-INF/micronaut/graphql/generated/codefirst/schema.graphqls")) {
            String sdl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(sdl.contains("title: String = \"Dune\""), sdl);
            assertTrue(sdl.contains("limit: Int = 2"), sdl);
            assertTrue(sdl.contains("genre: Genre = SCIENCE_FICTION"), sdl);
            assertTrue(sdl.contains("after: Date = \"1900-01-01\""), sdl);
        }

        assertEquals("Dune|2|SCIFI|1900-01-01", data("{ describeSearch(search: {}) }").get("describeSearch"));
        assertEquals("Emma|5|FICTION|2000-01-01",
                data("{ describeSearch(search: {title: \"Emma\", limit: 5, genre: FICTION, after: \"2000-01-01\"}) }").get("describeSearch"));
        // GraphQL keeps an explicit null, but for a primitive, which takes the default value
        assertEquals("null|2|null|null",
                data("{ describeSearch(search: {title: null, limit: null, genre: null, after: null}) }").get("describeSearch"));
    }

    @Inject
    JsonMapper jsonMapper;

    @Test
    void micronautSerializationGivesAMissingPropertyTheDefaultValueOfBindable() throws IOException {
        assertEquals(new BookSearch("Dune", 2, Genre.SCIFI, LocalDate.of(1900, 1, 1)), jsonMapper.readValue("{}", Argument.of(BookSearch.class)));
        assertEquals(new BookSearch("Emma", 2, Genre.SCIFI, LocalDate.of(1900, 1, 1)),
                jsonMapper.readValue("{\"title\":\"Emma\"}", Argument.of(BookSearch.class)));
    }

    @Test
    void anEmptyElementOfAListOfOptionalsIsNull() {
        List<?> tags = (List<?>) data("{ firstTags }").get("firstTags");

        assertEquals(Arrays.asList("classic", "rome", null, "pilgrimage"), tags.subList(0, 4));
    }

    @Test
    void anIgnoredRecordComponentIsNotAnInputField() {
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () ->
                data("mutation { addBook(input: {title: \"Emma\", importedBy: \"me\"}) { title } }"));

        assertEquals(422, e.getStatus().getCode());
        assertTrue(e.getResponse().getBody(String.class).orElse("").contains("importedBy"));
    }

    @Test
    void subscriptionsStreamEvents() {
        ExecutionResult result = executor.execute(GraphQLRequest.builder("subscription { bookFeed(count: 2) { title } }").build())
                .toCompletableFuture().join();
        assertTrue(result.getErrors().isEmpty(), () -> result.getErrors().toString());
        Publisher<ExecutionResult> events = result.getData();

        List<Object> titles = Flux.from(events)
                .map(event -> (Object) ((Map<?, ?>) event.<Map<String, Object>>getData().get("bookFeed")).get("title"))
                .collectList()
                .block();

        assertEquals(List.of("Dune", "SPQR"), titles);
    }

    private static List<Object> titles(Map<?, ?> connection) {
        return ((List<?>) connection.get("edges")).stream()
                .map(edge -> (Object) ((Map<?, ?>) ((Map<?, ?>) edge).get("node")).get("title"))
                .toList();
    }

    private Map<String, Object> data(String query) {
        Map<String, Object> response = client.toBlocking().retrieve(
                HttpRequest.POST("/graphql", Map.of("query", query)),
                Argument.mapOf(String.class, Object.class));
        assertNull(response.get("errors"), () -> String.valueOf(response.get("errors")));
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) response.get("data");
        return data;
    }
}
