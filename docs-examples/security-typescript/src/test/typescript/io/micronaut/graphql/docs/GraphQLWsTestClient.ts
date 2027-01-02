import { ClientWebSocket, OnMessage } from "java:io.micronaut.websocket.annotation";
import { AutoCloseable } from "java:java.lang";

/**
 * A graphql-ws client for the tests, which run on one event loop, as every loop has the messages it received.
 */
@ClientWebSocket({ uri: "/graphql-ws", subprotocol: "graphql-transport-ws" })
export abstract class GraphQLWsTestClient implements AutoCloseable {
    private readonly messages: string[] = [];

    @OnMessage
    onMessage(message: string): void {
        this.messages.push(message);
    }

    abstract send(message: string): void;

    abstract close(): void;

    /**
     * @returns the next message from the server, if it has arrived
     */
    poll(): string | null {
        return this.messages.shift() ?? null;
    }
}
