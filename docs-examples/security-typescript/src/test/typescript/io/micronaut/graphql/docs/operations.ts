import { EmbeddedServer } from "java:io.micronaut.runtime.server";
import { WebSocketClient } from "java:io.micronaut.websocket";
import { Assertions } from "java:org.junit.jupiter.api";
import { GraphQLWsTestClient } from "./GraphQLWsTestClient";

/**
 * @returns the first message the server answers an operation with, on a new graphql-ws connection
 */
export async function operation(server: EmbeddedServer, token: string, query: string): Promise<string> {
    const client = server.getApplicationContext().createBean(WebSocketClient, server.getURI());
    try {
        for await (const ws of client.connect(GraphQLWsTestClient, "/graphql-ws")) {
            ws.send(JSON.stringify({ type: "connection_init", payload: { token } }));
            Assertions.assertTrue((await next(ws)).includes("connection_ack"));
            ws.send(JSON.stringify({ id: "1", type: "subscribe", payload: { query } }));
            const answer = await next(ws);
            ws.close();
            return answer;
        }
        return Assertions.fail("No connection");
    } finally {
        client.close();
    }
}

/** Waits for up to 10 seconds, without blocking the event loop. */
async function next(ws: GraphQLWsTestClient): Promise<string> {
    for (let attempt = 0; attempt < 1000; attempt++) {
        const message = ws.poll();
        if (message !== null) {
            return message;
        }
        await new Promise(resolve => setTimeout(resolve, 10));
    }
    return Assertions.fail("No message from the server");
}
