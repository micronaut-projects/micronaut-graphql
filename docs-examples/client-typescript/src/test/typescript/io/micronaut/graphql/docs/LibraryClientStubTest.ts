// tag::imports[]
import { ApplicationContext } from "java:io.micronaut.context";
import { GraphQLStubServer } from "java:io.micronaut.graphql.client.test";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Map } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { LibraryClient } from "./LibraryClient";
// end::imports[]

// tag::clazz[]
@MicronautTest({ startApplication: false }) // starts the TypeScript runtime
export class LibraryClientStubTest {

    @Test
    async aBookOfAStubService(): Promise<void> {
        const stub = GraphQLStubServer.start(); // <1>
        const context = ApplicationContext.run(
            Map.of("micronaut.http.services.library.url", stub.uri().toString())); // <2>
        try {
            stub.on("BookById").thenData('{"book": {"id": "1", "title": "Excession", "pages": 451}}'); // <3>

            const client = context.getBean(LibraryClient);

            Assertions.assertEquals("Excession", (await client.bookById("1"))?.title);
            Assertions.assertEquals("1", stub.requests().get(0).variables().get("id")); // <4>
        } finally {
            context.close();
            stub.close();
        }
    }
}
// end::clazz[]
