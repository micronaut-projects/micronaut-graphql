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
package example.binding;

import graphql.ExecutionResult;
import graphql.GraphQL;
import io.micronaut.context.annotation.Property;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
@Property(name = "graphql.schema.printer.enabled", value = "true")
class GraphQLApiBindingTest {

    @Inject
    @Client("/")
    HttpClient client;

    @Inject
    Library library;

    @Inject
    GraphQL graphQL;

    @Test
    void resolvesRootFieldsPropertiesAndFieldMethods() {
        Map<String, Object> data = data("{ books(first: 2) { id title pages genre displayTitle reviews(limit: 2) } }");

        assertEquals(List.of(
                Map.of("id", "1", "title", "Dune", "pages", 412, "genre", "FICTION", "displayTitle", "Dune (1965)",
                        "reviews", List.of("Gripping", "Long")),
                nullablePages(Map.of("id", "2", "title", "SPQR", "genre", "HISTORY", "displayTitle", "SPQR (2015)",
                        "reviews", List.of("Gripping", "Long")))), data.get("books"));
    }

    @Test
    void batchedFieldIsResolvedOncePerRequest() {
        int before = library.authorBatches.get();

        Map<String, Object> data = data("{ books { title author { name } } }");

        assertEquals(before + 1, library.authorBatches.get());
        List<?> books = (List<?>) data.get("books");
        assertEquals(Map.of("title", "Dune", "author", Map.of("name", "Frank Herbert")), books.get(0));
        assertEquals(Map.of("title", "SPQR", "author", Map.of("name", "Mary Beard")), books.get(1));
    }

    @Test
    void nullableResultAndArgumentsBindByName() {
        Map<String, Object> data = data("{ book(id: \"missing\") { id } dune: book(id: \"1\") { title } }");

        assertNull(data.get("book"));
        assertEquals(Map.of("title", "Dune"), data.get("dune"));
    }

    @Test
    void unionAndInterfaceTypesResolveFromTheJavaClass() {
        Map<String, Object> data = data("""
                {
                  search(text: "Dune") { __typename ... on Book { title } }
                  author: node(id: "a2") { __typename id ... on Author { name } }
                  book: node(id: "2") { __typename id }
                }""");

        assertEquals(List.of(
                Map.of("__typename", "Book", "title", "Dune"),
                Map.of("__typename", "Book", "title", "Children of Dune")), data.get("search"));
        assertEquals(Map.of("__typename", "Author", "id", "a2", "name", "Mary Beard"), data.get("author"));
        assertEquals(Map.of("__typename", "Book", "id", "2"), data.get("book"));
    }

    @Test
    void blockingResolverRunsOffTheEventLoop() {
        String thread = (String) data("{ resolverThread }").get("resolverThread");

        assertFalse(thread.contains("eventLoop"), thread);
    }

    @Test
    void inputObjectsAreBuiltThroughIntrospection() {
        Map<String, Object> data = data("""
                mutation { addBook(input: {title: "The Histories", genre: HISTORY, authorId: "a2"}) { title pages genre author { name } } }""");

        assertEquals(nullablePages(Map.of("title", "The Histories", "genre", "HISTORY", "author", Map.of("name", "Mary Beard"))),
                data.get("addBook"));
        library.books.removeIf(book -> book.title().equals("The Histories"));
    }

    @Test
    void inputValueTellsAnOmittedFieldFromNull() {
        Map<String, Object> cleared = data("mutation { updateBook(id: \"3\", patch: {pages: null}) { title pages } }");
        Map<String, Object> renamed = data("mutation { updateBook(id: \"3\", patch: {title: \"Dune Messiah\"}) { title pages } }");
        data("mutation { updateBook(id: \"3\", patch: {title: \"Children of Dune\", pages: 444}) { title } }");

        assertEquals(nullablePages(Map.of("title", "Children of Dune")), cleared.get("updateBook"));
        assertEquals(nullablePages(Map.of("title", "Dune Messiah")), renamed.get("updateBook"));
    }

    @Test
    void constraintViolationsAreReportedWithTheArgumentPath() {
        Map<String, Object> response = execute("""
                mutation { addBook(input: {title: "", pages: -1, genre: HISTORY, authorId: "a2"}) { title } }""");
        Map<String, Object> negative = execute("{ books(first: -1) { title } }");

        Map<?, ?> error = (Map<?, ?>) ((List<?>) response.get("errors")).get(0);
        Map<?, ?> extensions = (Map<?, ?>) error.get("extensions");
        assertEquals("BAD_REQUEST", extensions.get("classification"));
        assertEquals(List.of("input.pages", "input.title"),
                ((List<?>) extensions.get("violations")).stream().map(v -> ((Map<?, ?>) v).get("path")).sorted().toList());
        assertEquals(List.of("addBook"), error.get("path"));
        Map<?, ?> negativeError = (Map<?, ?>) ((List<?>) negative.get("errors")).get(0);
        assertTrue(((String) negativeError.get("message")).startsWith("Invalid arguments: first: "), String.valueOf(negativeError));
        assertTrue(library.books.stream().noneMatch(book -> book.title().isEmpty()));
    }

    @Test
    void constraintViolationPathsIndexTheListElement() {
        Map<String, Object> response = execute("""
                mutation {
                  addChapters(chapters: [{title: "One"}, {title: ""}], shelf: {chapters: [{title: " "}], tags: ["a", ""]})
                }""");

        Map<?, ?> error = (Map<?, ?>) ((List<?>) response.get("errors")).get(0);
        Map<?, ?> extensions = (Map<?, ?>) error.get("extensions");
        assertEquals(List.of("chapters[1].title", "shelf.chapters[0].title", "shelf.tags[1]"),
                ((List<?>) extensions.get("violations")).stream().map(v -> ((Map<?, ?>) v).get("path")).sorted().toList(),
                String.valueOf(error));
    }

    @Test
    void constraintViolationPathsNameTheArgumentAndInputFieldsAsTheSchemaDoes() {
        Map<String, Object> response = execute("""
                mutation {
                  addSections(sections: [{heading: "One", labels: ["a", ""], sub: {heading: " "}}, {heading: ""}])
                }""");

        Map<?, ?> error = (Map<?, ?>) ((List<?>) response.get("errors")).get(0);
        Map<?, ?> extensions = (Map<?, ?>) error.get("extensions");
        assertEquals(List.of("sections[0].labels[1]", "sections[0].sub.heading", "sections[1].heading"),
                ((List<?>) extensions.get("violations")).stream().map(v -> ((Map<?, ?>) v).get("path")).sorted().toList(),
                String.valueOf(error));
    }

    @Test
    void constraintViolationPathsNameTheInputFieldOfAConstructorParameterAsItsPropertyDoes() {
        Map<String, Object> response = execute("mutation { addNotice(notice: {message: \" \"}) }");

        Map<?, ?> error = (Map<?, ?>) ((List<?>) response.get("errors")).get(0);
        Map<?, ?> extensions = (Map<?, ?>) error.get("extensions");
        assertEquals(List.of("notice.message"),
                ((List<?>) extensions.get("violations")).stream().map(v -> ((Map<?, ?>) v).get("path")).toList(),
                String.valueOf(error));
        assertEquals(Map.of("addNotice", "Closed"), data("mutation { addNotice(notice: {message: \"Closed\"}) }"));
    }

    @Test
    void constraintViolationPathsFollowAnOptionalArgument() {
        Map<String, Object> response = execute("""
                mutation {
                  addSection(section: {heading: "", sub: {heading: " "}})
                }""");

        Map<?, ?> error = (Map<?, ?>) ((List<?>) response.get("errors")).get(0);
        Map<?, ?> extensions = (Map<?, ?>) error.get("extensions");
        assertEquals(List.of("section.heading", "section.sub.heading"),
                ((List<?>) extensions.get("violations")).stream().map(v -> ((Map<?, ?>) v).get("path")).sorted().toList(),
                String.valueOf(error));
    }

    @Test
    void theInputObjectOfAnInputValueIsValidatedUnlessItIsOmitted() {
        Map<String, Object> response = execute("""
                mutation {
                  changeSection(section: {heading: "", sub: {heading: " "}})
                }""");

        Map<?, ?> error = (Map<?, ?>) ((List<?>) response.get("errors")).get(0);
        Map<?, ?> extensions = (Map<?, ?>) error.get("extensions");
        assertEquals(List.of("section.heading", "section.sub.heading"),
                ((List<?>) extensions.get("violations")).stream().map(v -> ((Map<?, ?>) v).get("path")).sorted().toList(),
                String.valueOf(error));
        assertEquals(Map.of("changeSection", "changed"), data("mutation { changeSection(section: {heading: \"One\"}) }"));
        assertEquals(Map.of("changeSection", "null"), data("mutation { changeSection(section: null) }"));
        assertEquals(Map.of("changeSection", "omitted"), data("mutation { changeSection }"));
    }

    @Test
    void schemaIsPrinted() {
        String schema = client.toBlocking().retrieve(HttpRequest.GET("/graphql/schema").accept(MediaType.TEXT_PLAIN_TYPE));

        assertTrue(schema.contains("type Book implements Node"), schema);
        assertTrue(schema.contains("union SearchResult = Author | Book") || schema.contains("union SearchResult = Book | Author"), schema);
    }

    @Test
    void singleValuedAndStreamedListsResolveTheirElements() {
        Map<String, Object> data = data("{ booksLater { title } booksStream { title } }");

        List<Map<String, Object>> titles = library.books.stream().map(book -> Map.<String, Object>of("title", book.title())).toList();
        assertEquals(titles, data.get("booksLater"));
        assertEquals(titles, data.get("booksStream"));
    }

    @Test
    void aStreamedBatchGivesEachObjectItsList() {
        // a batch of one book
        assertEquals(Map.of("tags", List.of("fiction", "id-1")), data("{ book(id: \"1\") { tags } }").get("book"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> books = (List<Map<String, Object>>) data("{ books { tags } }").get("books");
        assertEquals(List.of("history", "id-2"), books.get(1).get("tags"));
    }

    @Test
    void aRenamedEnumConstantIsAnArgumentAndAResult() {
        Map<String, Object> data = data("""
                mutation { addBook(input: {title: "Essays", genre: ESSAYS, authorId: "a2"}) { genre } }""");

        assertEquals(Map.of("genre", "ESSAYS"), data.get("addBook"));
        assertTrue(library.books.stream().anyMatch(book -> book.genre() == Genre.NON_FICTION));
        library.books.removeIf(book -> book.title().equals("Essays"));
    }

    @Test
    void anOmittedInputFieldIsToldApartOnASetter() {
        assertEquals(Map.of("rate", "omitted"), data("mutation { rate(note: {text: \"Good\"}) }"));
        assertEquals(Map.of("rate", "null"), data("mutation { rate(note: {rating: null}) }"));
        assertEquals(Map.of("rate", "4"), data("mutation { rate(note: {rating: 4}) }"));
        Map<String, Object> invalid = execute("mutation { rate(note: {rating: 0}) }");
        assertTrue(invalid.get("errors") instanceof List<?> errors && !errors.isEmpty(), String.valueOf(invalid));
    }

    @Test
    void aSubscriptionMethodRunsOnItsExecutor() {
        ExecutionResult result = graphQL.execute("subscription { subscriptionThread }");
        Publisher<ExecutionResult> events = result.getData();
        ExecutionResult first = Flux.from(events).blockFirst(Duration.ofSeconds(5));

        Map<String, Object> data = first.getData();
        assertTrue(((String) data.get("subscriptionThread")).startsWith("graphql-subscriptions"), String.valueOf(data));
    }

    private Map<String, Object> execute(String query) {
        return client.toBlocking().exchange(
                HttpRequest.POST("/graphql", Map.of("query", query)),
                Argument.mapOf(String.class, Object.class)).body();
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

    private static Map<String, Object> nullablePages(Map<String, Object> values) {
        Map<String, Object> map = new LinkedHashMap<>(values);
        map.put("pages", null);
        return map;
    }
}
