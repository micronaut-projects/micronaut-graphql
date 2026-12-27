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
package example.client;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.Post;
import io.micronaut.json.JsonMapper;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;

/**
 * A stub GraphQL over HTTP service, without the GraphQL server module: it answers with canned
 * {@code application/graphql-response+json} bodies, and with server-sent events to a subscription.
 */
@Controller("/graphql")
public class StubGraphQLApi {

    private static final MediaType GRAPHQL_RESPONSE = MediaType.of("application/graphql-response+json");

    private final JsonMapper jsonMapper;

    StubGraphQLApi(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @Post(consumes = MediaType.APPLICATION_JSON, produces = {"application/graphql-response+json", MediaType.TEXT_EVENT_STREAM})
    HttpResponse<String> respond(@Body Map<String, Object> body, @Nullable @Header("Accept") String accept) {
        String query = String.valueOf(body.get("query"));
        Map<?, ?> variables = body.get("variables") instanceof Map<?, ?> map ? map : Map.of();
        if (query.startsWith("subscription")) {
            int count = ((Number) variables.get("count")).intValue();
            StringBuilder events = new StringBuilder();
            for (int i = 1; i <= count; i++) {
                events.append("event: next\ndata: {\"data\":{\"ticks\":").append(i).append("}}\n\n");
            }
            events.append("event: complete\ndata:\n\n");
            return HttpResponse.ok(events.toString()).contentType(MediaType.TEXT_EVENT_STREAM_TYPE);
        }
        if (query.contains("edition")) {
            // the variables as received, as a text and again as the fields
            return graphql(HttpStatus.OK, "{\"data\":{\"edition\":{\"sent\":" + write(write(variables))
                + ",\"at\":" + write(variables.get("at")) + ",\"reprints\":" + write(variables.get("reprints")) + "}}}");
        }
        if (query.contains("addBook")) {
            Map<?, ?> input = (Map<?, ?>) variables.get("input");
            return graphql(HttpStatus.OK, "{\"data\":{\"addBook\":{\"id\":\"3\",\"title\":" + write(input.get("title"))
                + ",\"tags\":" + write(input.get("tags")) + "}}}");
        }
        if (query.contains("updateBook")) {
            // the JSON of the patch, as a text
            return graphql(HttpStatus.OK, "{\"data\":{\"updateBook\":" + write(write(variables.get("patch"))) + "}}");
        }
        if (query.contains("items")) {
            // as a service does, the type is named only when the document asks for it
            boolean typed = query.contains("__typename");
            return graphql(HttpStatus.OK, "{\"data\":{\"items\":[{" + (typed ? "\"__typename\":\"Book\"," : "") + "\"title\":\"Excession\"},{"
                + (typed ? "\"__typename\":\"Film\"," : "") + "\"minutes\":90}]}}");
        }
        if (query.contains("fail")) {
            return graphql(HttpStatus.OK, "{\"errors\":[{\"message\":\"Boom\",\"path\":[\"fail\"]}],\"data\":{\"fail\":null}}");
        }
        Object id = variables.get("id");
        if ("bad".equals(id)) {
            // a request that the service did not execute
            return graphql(HttpStatus.BAD_REQUEST, "{\"errors\":[{\"message\":\"The id is not valid\"}]}");
        }
        if ("1".equals(id)) {
            return graphql(HttpStatus.OK, "{\"data\":{\"book\":{\"id\":\"1\",\"title\":\"Excession\",\"tags\":[\"sf\"]}}}");
        }
        return graphql(HttpStatus.OK, "{\"data\":{\"book\":null}}");
    }

    private String write(@Nullable Object value) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static HttpResponse<String> graphql(HttpStatus status, String json) {
        return HttpResponse.<String>status(status).body(json).contentType(GRAPHQL_RESPONSE);
    }
}
