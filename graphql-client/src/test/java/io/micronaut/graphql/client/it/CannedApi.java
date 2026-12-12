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
package io.micronaut.graphql.client.it;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Post;
import io.micronaut.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;

/**
 * Answers GraphQL requests with canned responses, chosen by the variable {@code kind}.
 */
@Controller("/canned")
public class CannedApi {

    private final JsonMapper jsonMapper;

    CannedApi(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @Post(consumes = MediaType.APPLICATION_JSON, produces = {MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM})
    HttpResponse<String> respond(@Body Map<String, Object> body) {
        Object kind = body.get("variables") instanceof Map<?, ?> variables ? variables.get("kind") : null;
        return switch (String.valueOf(kind)) {
            case "extensions" -> json("{\"data\":{\"value\":\"v\"},\"extensions\":{\"trace\":null}}");
            case "empty" -> json("{}");
            case "empty-errors" -> json("{\"errors\":[]}");
            case "errors-not-a-list" -> json("{\"errors\":{\"message\":\"m\"}}");
            case "error-without-message" -> json("{\"errors\":[{\"path\":[\"value\"]}]}");
            case "data-not-an-object" -> json("{\"data\":1}");
            case "partial" -> json("{\"data\":{\"value\":\"v\"},\"errors\":[{\"message\":\"m\",\"path\":[\"value\"]}]}");
            case "null-value" -> json("{\"data\":{\"value\":null}}");
            // the variables as they were sent, as JSON, so that their types are kept
            case "variables" -> json("{\"data\":{\"value\":" + write(body.get("variables")) + "}}");
            case "secret" -> json("{\"data\":{\"value\":{\"secret\":\"s3cr3t-payload\"}}}");
            case "empty-event" -> events("event: next\ndata: {}\n\n");
            case "empty-errors-event" -> events("event: next\ndata: {\"errors\":[]}\n\n");
            case "data-not-an-object-event" -> events("event: next\ndata: {\"data\":[]}\n\n");
            case "oversized-event" -> events("event: next\ndata: " + "x".repeat(200_000));
            default -> HttpResponse.badRequest();
        };
    }

    private String write(Object value) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static HttpResponse<String> json(String json) {
        return HttpResponse.ok(json).contentType(MediaType.APPLICATION_JSON_TYPE);
    }

    private static HttpResponse<String> events(String events) {
        return HttpResponse.ok(events).contentType(MediaType.TEXT_EVENT_STREAM_TYPE);
    }
}
