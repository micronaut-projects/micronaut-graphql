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
package io.micronaut.graphql.docs;

import io.micronaut.websocket.annotation.ClientWebSocket;
import io.micronaut.websocket.annotation.OnMessage;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * A graphql-ws client for the tests, which queues the messages of the server.
 */
@ClientWebSocket(uri = "/graphql-ws", subprotocol = "graphql-transport-ws")
public abstract class GraphQLWsTestClient implements AutoCloseable {

    private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();

    @OnMessage
    void onMessage(String message) {
        messages.add(message);
    }

    public abstract void send(String message);

    /**
     * @return the next message from the server, waiting for up to 10 seconds
     */
    String next() throws InterruptedException {
        String message = messages.poll(10, TimeUnit.SECONDS);
        if (message == null) {
            throw new AssertionError("No message from the server");
        }
        return message;
    }
}
