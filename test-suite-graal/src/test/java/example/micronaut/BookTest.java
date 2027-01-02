package example.micronaut;

import graphql.GraphQL;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

@MicronautTest
public class BookTest {

    @Inject
    @Client("/")
    HttpClient client;

    @Inject
    EmbeddedServer embeddedServer;

    @Inject
    GraphQL graphQL;

    @Test
    void testDocumentCache() {
        // the cache is on unless an instrumentation changes documents, which a native image can only
        // tell when the lookup of the instrumentation's method is registered
        assertEquals("CachingPreparsedDocumentProvider", graphQL.getPreparsedDocumentProvider().getClass().getSimpleName());
    }

    @Test
    void testGraphQL() {
        MutableHttpRequest<Object> get = HttpRequest.GET("graphql");
        get.getParameters().add("query", "{ bookById(id:\"book-1\") { name, pageCount, author { firstName, lastName}, imprint { name } }  }");

        Map result = client.toBlocking().retrieve(get, Map.class);

        verifyGraphQLResult(result);
    }

    @Test
    void cursorsAndSizesThatNoPageHasAreRefused() {
        BookPageQueries.refusesInvalidArguments(client);
    }

    @Test
    void theSchemaFirstFactoryPagesTheBooks() {
        Map<String, Object> first = BookPageQueries.page(client, "bookPage(first: 2)");
        assertEquals(List.of(
            Map.of("node", Map.of("name", "Harry Potter and the Philosopher's Stone"), "cursor", "0"),
            Map.of("node", Map.of("name", "Moby Dick"), "cursor", "1")), first.get("edges"));
        assertEquals(Map.of("hasNextPage", true, "endCursor", "1"), first.get("pageInfo"));

        Map<String, Object> rest = BookPageQueries.page(client, "bookPage(after: \"1\")");
        assertEquals(List.of(Map.of("node", Map.of("name", "Interview with the vampire"), "cursor", "2")), rest.get("edges"));
        assertEquals(Map.of("hasNextPage", false, "endCursor", "2"), rest.get("pageInfo"));
    }

    @Test
    void testOneOfInput() {
        Map<?, ?> result = findBook(Map.of("name", "Moby Dick"));

        assertEquals(Map.of("findBook", Map.of("id", "book-2")), result.get("data"));
    }

    @Test
    void testOneOfInputWithTwoKeys() {
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class,
            () -> findBook(Map.of("id", "book-1", "name", "Moby Dick")));

        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, e.getStatus());
        Map<?, ?> result = e.getResponse().getBody(Map.class).orElseThrow();
        Map<?, ?> error = (Map<?, ?>) ((List<?>) result.get("errors")).get(0);
        // GraphQL Java reads the resource bundle of this message only for this error
        assertEquals("Exactly one key must be specified for OneOf type 'BookBy'.", error.get("message"));
    }

    private Map<?, ?> findBook(Map<String, Object> by) {
        HttpRequest<?> request = HttpRequest.POST("graphql", Map.of(
            "query", "query($by: BookBy!) { findBook(by: $by) { id } }",
            "variables", Map.of("by", by)));
        return client.toBlocking().retrieve(request, Argument.of(Map.class), Argument.of(Map.class));
    }

    private void verifyGraphQLResult(Map result) {
        assertNotNull(result);

        Map dataMap = (Map)result.get("data");
        assertNotNull(dataMap);
        assertEquals(1, dataMap.size());

        Map bookByIdMap = (Map)dataMap.get("bookById");
        assertNotNull(bookByIdMap);
        assertEquals(4, bookByIdMap.size());
        assertEquals("Harry Potter and the Philosopher's Stone", bookByIdMap.get("name"));
        assertEquals(223, bookByIdMap.get("pageCount"));

        Map authorMap = (Map)bookByIdMap.get("author");
        assertNotNull(authorMap);
        assertEquals(2, authorMap.size());
        assertEquals("Joanne", authorMap.get("firstName"));
        assertEquals("Rowling", authorMap.get("lastName"));

        // read from the introspection of a type that is not registered for reflection, which the
        // annotation processor checked, so that its access annotations need no reflection either
        Map imprintMap = (Map)bookByIdMap.get("imprint");
        assertNotNull(imprintMap);
        assertEquals("Bloomsbury", imprintMap.get("name"));
    }
}
