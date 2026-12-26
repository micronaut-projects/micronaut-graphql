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

import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import io.micronaut.websocket.CloseReason;
import io.micronaut.websocket.WebSocketSession;
import io.micronaut.websocket.annotation.OnMessage;
import io.micronaut.websocket.annotation.OnOpen;
import io.micronaut.websocket.annotation.ServerWebSocket;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A {@code graphql-transport-ws} endpoint that acknowledges the connection and answers a
 * subscription with the message its {@code kind} variable names.
 */
@ServerWebSocket(value = "/canned-ws", subprotocols = "graphql-transport-ws")
public class CannedWebSocket {

    private final JsonMapper jsonMapper;
    private final AtomicInteger connections = new AtomicInteger();
    private final AtomicInteger dropsRemaining = new AtomicInteger();
    private final AtomicInteger pingsReceived = new AtomicInteger();
    private final Set<String> seenOperationIds = ConcurrentHashMap.newKeySet();
    private final List<String> authorizations = new CopyOnWriteArrayList<>();

    public CannedWebSocket(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    public int getConnections() {
        return connections.get();
    }

    public int getPingsReceived() {
        return pingsReceived.get();
    }

    public Set<String> getSeenOperationIds() {
        return seenOperationIds;
    }

    /**
     * @return the Authorization header of each connection
     */
    public List<String> getAuthorizations() {
        return authorizations;
    }

    public void resetTracking(int dropsToSimulate) {
        connections.set(0);
        pingsReceived.set(0);
        seenOperationIds.clear();
        authorizations.clear();
        dropsRemaining.set(dropsToSimulate);
    }

    @OnOpen
    public void onOpen(HttpRequest<?> request) {
        connections.incrementAndGet();
        authorizations.add(String.valueOf(request.getHeaders().get(HttpHeaders.AUTHORIZATION)));
    }

    @OnMessage
    public void onMessage(String text, WebSocketSession session) throws IOException {
        JsonNode message = jsonMapper.readValue(text, JsonNode.class);
        String type = message.get("type").getStringValue();
        if ("ping".equals(type)) {
            pingsReceived.incrementAndGet();
            session.sendSync("{\"type\":\"pong\"}", MediaType.TEXT_PLAIN_TYPE);
            return;
        }
        String reply = reply(message, type, session);
        if (reply != null) {
            session.sendSync(reply, MediaType.TEXT_PLAIN_TYPE);
        }
    }

    private String reply(JsonNode message, String type, WebSocketSession session) throws IOException {
        if (type.equals("connection_init")) {
            return "{\"type\":\"connection_ack\"}";
        } else if (!type.equals("subscribe")) {
            return null;
        }
        String id = message.get("id").getStringValue();
        seenOperationIds.add(id);
        String kind = message.get("payload").get("variables").get("kind").getStringValue();
        return switch (kind) {
            case "empty-error" -> "{\"type\":\"error\",\"id\":\"" + id + "\",\"payload\":[]}";
            case "error-without-message" -> "{\"type\":\"error\",\"id\":\"" + id + "\",\"payload\":[{\"path\":[\"value\"]}]}";
            case "error" -> "{\"type\":\"error\",\"id\":\"" + id + "\",\"payload\":[{\"message\":\"Not valid\"}]}";
            case "data-not-an-object" -> "{\"type\":\"next\",\"id\":\"" + id + "\",\"payload\":{\"data\":\"text\"}}";
            // the variables as they were sent
            case "variables" -> "{\"type\":\"next\",\"id\":\"" + id + "\",\"payload\":{\"data\":{\"value\":"
                + jsonMapper.writeValueAsString(message.get("payload").get("variables")) + "}}}";
            case "multiplex-a" -> "{\"type\":\"next\",\"id\":\"" + id + "\",\"payload\":{\"data\":{\"value\":\"a-" + id + "\"}}}";
            case "multiplex-b" -> "{\"type\":\"next\",\"id\":\"" + id + "\",\"payload\":{\"data\":{\"value\":\"b-" + id + "\"}}}";
            case "reconnect" -> {
                if (dropsRemaining.getAndDecrement() > 0) {
                    session.close(CloseReason.GOING_AWAY);
                    yield null;
                }
                session.sendSync("{\"type\":\"next\",\"id\":\"" + id + "\",\"payload\":{\"data\":{\"value\":\"recovered\"}}}",
                    MediaType.TEXT_PLAIN_TYPE);
                yield "{\"type\":\"complete\",\"id\":\"" + id + "\"}";
            }
            default -> throw new IllegalArgumentException(kind);
        };
    }
}
