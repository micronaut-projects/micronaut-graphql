// tag::imports[]
import { GraphQLClientException } from "java:io.micronaut.graphql.client";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import type { int } from "micronaut";
import { BookInput } from "./BookInput";
import { LibraryClient } from "./LibraryClient";
// end::imports[]
import { BranchLibraryClient } from "./BranchLibraryClient";
import { BranchRecorder } from "./BranchRecorder";

// tag::clazz[]
@MicronautTest
export class LibraryClientTest {

    @Inject
    private client!: LibraryClient; // <1>

    @Test
    async books(): Promise<void> {
        Assertions.assertEquals("Excession", (await this.client.books())[0]!.title);
        Assertions.assertEquals("Ancillary Justice", (await this.client.book("2"))!.title);
        Assertions.assertNull(await this.client.book("42"));
    }
// end::clazz[]

    @Inject
    private branchClient!: BranchLibraryClient;

    @Inject
    private branchRecorder!: BranchRecorder;

    @Test
    async filterOfOneClient(): Promise<void> {
        const before = this.branchRecorder.requests();
        await this.client.books();
        Assertions.assertEquals(before, this.branchRecorder.requests());
        await this.branchClient.books();
        Assertions.assertEquals(before + 1, this.branchRecorder.requests());
    }

    @Test
    async bookById(): Promise<void> {
        Assertions.assertEquals("Excession", (await this.client.bookById("1"))!.title);
        Assertions.assertEquals("Excession", await this.client.title("1"));
    }

    @Test
    async addBook(): Promise<void> {
        const book = await this.client.addBook(new BookInput("Leviathan Wakes", 592));
        Assertions.assertEquals("Leviathan Wakes", (await this.client.book(book.id))!.title);
    }

    @Test
    async asynchronous(): Promise<void> {
        Assertions.assertEquals("Excession", (await this.client.booksAsync())[0]!.title);
    }

    @Test
    async errors(): Promise<void> {
        const client = this.client;
        // tag::errors[]
        const response = await client.booksOfClosedLibrary(); // <1>
        Assertions.assertEquals("closed", response.errors().get(0).pathString());
        Assertions.assertEquals("Excession", response.data()![0]!.title);
        // end::errors[]
    }

    @Test
    async exception(): Promise<void> {
        const client = this.client;
        // tag::exception[]
        try {
            await client.booksOfClosedLibraryOrFail(); // <1>
            Assertions.fail("the library is closed");
        } catch (e) {
            if (!(e instanceof GraphQLClientException)) {
                throw e;
            }
            Assertions.assertEquals("closed", e.getErrors().get(0).pathString());
        }
        // end::exception[]
    }

    @Test
    async subscription(): Promise<void> {
        const client = this.client;
        // tag::subscription[]
        const ticks: int[] = [];
        for await (const tick of client.ticks(3)) {
            ticks.push(tick);
        }
        Assertions.assertEquals("1,2,3", ticks.join());
        // end::subscription[]
    }
// tag::clazz[]
}
// end::clazz[]
