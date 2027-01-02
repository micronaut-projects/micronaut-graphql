package example.micronaut;

import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Post;

import java.util.List;
import java.util.Map;

/**
 * Answers a GraphQL request with the JSON text of its variables, as they were sent, and with a book.
 */
@Controller("/echo")
class EchoController {

    private static final String VARIABLES = "\"variables\":";

    @Post
    Map<String, Object> echo(@Body String request) {
        int start = request.indexOf(VARIABLES);
        String variables = start < 0 ? "none" : request.substring(start + VARIABLES.length(), request.length() - 1);
        Map<String, Object> book = Map.of("title", "Matter", "chapters", List.of(Map.of("title", "Factory", "pages", 12)));
        return Map.of("data", Map.of("value", variables, "book", book));
    }

    @Post("/item")
    Map<String, Object> item(@Body Map<String, Object> request) {
        String query = (String) request.get("query");
        if (query.contains("box")) {
            // as a service does, the type is named only where the document asks for it
            Map<String, Object> top = query.contains("topItem { __typename") ? Map.of("__typename", "Book", "title", "Matter") : Map.of("title", "Matter");
            return Map.of("data", Map.of("box", Map.of("__typename", "Box", "topItem", top)));
        }
        Map<String, Object> book = query.contains("__typename") ? Map.of("__typename", "Book", "title", "Matter") : Map.of("title", "Matter");
        if (query.contains("shelf")) {
            Map<String, Object> first = query.contains("first { __typename") ? Map.of("__typename", "Book", "title", "Matter") : Map.of("title", "Matter");
            return Map.of("data", Map.of("shelf", Map.of("first", first), "item", Map.of("title", "Matter")));
        }
        return Map.of("data", Map.of(query.contains("book") ? "book" : "item", book));
    }

    @Post("/person")
    Map<String, Object> person(@Body Map<String, Object> request) {
        Map<?, ?> variables = (Map<?, ?>) request.get("variables");
        if (variables.get("contact") instanceof Map<?, ?> contact) {
            return Map.of("data", Map.of("contact", contact.keySet().toString()));
        }
        Map<?, ?> person = (Map<?, ?>) variables.get("person");
        // fails for another name
        return Map.of("data", Map.of("echo", Map.of("firstName", person.get("firstName"))));
    }
}
