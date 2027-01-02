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

import io.micronaut.http.MediaType;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import io.micronaut.websocket.WebSocketSession;
import io.micronaut.websocket.annotation.OnMessage;
import io.micronaut.websocket.annotation.ServerWebSocket;

import java.io.IOException;

/**
 * A stub {@code graphql-transport-ws} endpoint, without the GraphQL server module: it acknowledges
 * the connection, and answers a subscription to {@code ticks} with each tick, then completes it.
 */
@ServerWebSocket(value = "/graphql-ws", subprotocols = "graphql-transport-ws")
public class StubGraphQLWebSocket {

    private final JsonMapper jsonMapper;

    StubGraphQLWebSocket(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @OnMessage
    void onMessage(String text, WebSocketSession session) throws IOException {
        JsonNode message = jsonMapper.readValue(text, JsonNode.class);
        String type = message.get("type").getStringValue();
        switch (type) {
            case "connection_init" -> session.sendSync("{\"type\":\"connection_ack\"}", MediaType.TEXT_PLAIN_TYPE);
            case "ping" -> session.sendSync("{\"type\":\"pong\"}", MediaType.TEXT_PLAIN_TYPE);
            case "subscribe" -> {
                String id = message.get("id").getStringValue();
                int count = message.get("payload").get("variables").get("count").getIntValue();
                for (int i = 1; i <= count; i++) {
                    session.sendSync("{\"type\":\"next\",\"id\":\"" + id + "\",\"payload\":{\"data\":{\"ticks\":" + i + "}}}",
                        MediaType.TEXT_PLAIN_TYPE);
                }
                session.sendSync("{\"type\":\"complete\",\"id\":\"" + id + "\"}", MediaType.TEXT_PLAIN_TYPE);
            }
            default -> {
            }
        }
    }
}
