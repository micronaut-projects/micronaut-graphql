// tag::imports[]
import { Property } from "java:io.micronaut.context.annotation";
import { GraphQLTester, HttpGraphQLTransport } from "java:io.micronaut.graphql.test";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { JsonMapper } from "java:io.micronaut.json";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Map as JavaMap } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";
// end::imports[]
import { HeaderRecorder } from "./HeaderRecorder";

@Property({ name: "spec.name", value: "BookHttpTest" })
// tag::clazz[]
@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
export class BookHttpTest {

    @Inject
    @Client("/")
    private client!: HttpClient;

    @Inject
    private jsonMapper!: JsonMapper;

    @Test
    books(): void {
        const tester = GraphQLTester.create(new HttpGraphQLTransport(this.client, "/graphql", this.jsonMapper), this.jsonMapper);
        tester.document("{ books { title } }").executeAndVerify();
    }
    // end::clazz[]

    // tag::headers[]
    @Test
    booksWithHeaders(): void {
        const tester = GraphQLTester.create(new HttpGraphQLTransport(this.client, "/graphql", this.jsonMapper), this.jsonMapper);
        tester.document("{ books { title } }")
            .header("X-Request-Id", "123")
            .headers(JavaMap.of("Accept-Language", "en"))
            .executeAndVerify();
    }
    // end::headers[]

    @Inject
    private recorder!: HeaderRecorder;

    @Test
    theHeadersReachTheServer(): void {
        this.booksWithHeaders();
        Assertions.assertEquals("X-Request-Id=123,Accept-Language=en", this.recorder.lastHeaders());
    }
// tag::clazz[]
}
// end::clazz[]
