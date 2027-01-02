import { Property } from "java:io.micronaut.context.annotation";
import { GraphQLTester } from "java:io.micronaut.graphql.test";
import { HttpHeaders, HttpRequest } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
import { List, Map as JavaMap } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";

const QUERY = '{ book(id: "1") { title ... @defer(label: "author") { author { name } } } }';

const DELIMITER = "\r\n---\r\n";
const CLOSE_DELIMITER = "\r\n-----\r\n";
const PART_HEADERS = "Content-Type: application/json; charset=utf-8\r\n\r\n";

@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
@Property({ name: "graphql.execution.incremental.enabled", value: "true" })
export class DeferTest {

    @Inject
    private tester!: GraphQLTester;

    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    deferredAuthor(): void {
        // tag::defer[]
        const responses = this.tester
            .document('{ book(id: "1") { title ... @defer(label: "author") { author { name } } } }')
            .executeIncremental() // <1>
            .take(2);
        responses.get(0).path("book.title").entity(JavaString).isEqualTo("Excession"); // <2>
        const payload = responses.get(1).toMap(); // <3>
        // end::defer[]
        Assertions.assertEquals(JavaMap.of<string, any>(
            "incremental", List.of(JavaMap.of<string, any>(
                "path", List.of("book"),
                "label", "author",
                "data", JavaMap.of("author", JavaMap.of("name", "Iain M. Banks")))),
            "hasNext", false), payload);
    }

    @Test
    async multipartResponse(): Promise<void> {
        const response = (await this.client.exchange(HttpRequest.POST("/graphql", { query: QUERY })
            .header(HttpHeaders.ACCEPT, "multipart/mixed;deferSpec=20220824, application/json"), JavaString))!;
        const body = response.body()!;

        Assertions.assertEquals('multipart/mixed; boundary="-"; deferSpec=20220824', response.header(HttpHeaders.CONTENT_TYPE));
        // the framing: a delimiter line before each part, and the close delimiter line after the last
        Assertions.assertTrue(body.startsWith(DELIMITER), body);
        Assertions.assertTrue(body.endsWith(CLOSE_DELIMITER), body);
        const parts = body.slice(DELIMITER.length, -CLOSE_DELIMITER.length).split(DELIMITER);
        Assertions.assertEquals(2, parts.length, body);
        for (const part of parts) {
            Assertions.assertTrue(part.startsWith(PART_HEADERS), part);
        }

        const first = JSON.parse(parts[0]!.slice(PART_HEADERS.length));
        Assertions.assertEquals("Excession", first.data.book.title);
        Assertions.assertTrue(first.hasNext);

        const second = JSON.parse(parts[1]!.slice(PART_HEADERS.length));
        Assertions.assertEquals("author", second.incremental[0].label);
        Assertions.assertEquals("book", second.incremental[0].path.join("."));
        Assertions.assertEquals("Iain M. Banks", second.incremental[0].data.author.name);
        Assertions.assertFalse(second.hasNext);
    }

    @Test
    async refusedWithoutMultipart(): Promise<void> {
        let status = 200;
        try {
            await this.client.exchange(HttpRequest.POST("/graphql", { query: QUERY })
                .header(HttpHeaders.ACCEPT, "application/json"), JavaString);
        } catch (e) {
            if (!(e instanceof HttpClientResponseException)) {
                throw e;
            }
            status = e.code();
        }
        Assertions.assertEquals(406, status);
    }
}
