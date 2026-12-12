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

import io.micronaut.http.MediaType;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import io.micronaut.websocket.WebSocketSession;
import io.micronaut.websocket.annotation.OnMessage;
import io.micronaut.websocket.annotation.ServerWebSocket;

import java.io.IOException;

/**
 * A {@code graphql-transport-ws} endpoint that acknowledges the connection and answers a
 * subscription with the message its {@code kind} variable names.
 */
@ServerWebSocket(value = "/canned-ws", subprotocols = "graphql-transport-ws")
public class CannedWebSocket {

    private final JsonMapper jsonMapper;

    public CannedWebSocket(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @OnMessage
    public void onMessage(String text, WebSocketSession session) throws IOException {
        session.sendSync(reply(text), MediaType.TEXT_PLAIN_TYPE);
    }

    private String reply(String text) throws IOException {
        JsonNode message = jsonMapper.readValue(text, JsonNode.class);
        String type = message.get("type").getStringValue();
        if (type.equals("connection_init")) {
            return "{\"type\":\"connection_ack\"}";
        } else if (!type.equals("subscribe")) {
            return "{\"type\":\"pong\"}";
        }
        String id = message.get("id").getStringValue();
        String kind = message.get("payload").get("variables").get("kind").getStringValue();
        return switch (kind) {
            case "empty-error" -> "{\"type\":\"error\",\"id\":\"" + id + "\",\"payload\":[]}";
            case "error-without-message" -> "{\"type\":\"error\",\"id\":\"" + id + "\",\"payload\":[{\"path\":[\"value\"]}]}";
            case "error" -> "{\"type\":\"error\",\"id\":\"" + id + "\",\"payload\":[{\"message\":\"Not valid\"}]}";
            case "data-not-an-object" -> "{\"type\":\"next\",\"id\":\"" + id + "\",\"payload\":{\"data\":\"text\"}}";
            default -> throw new IllegalArgumentException(kind);
        };
    }
}
