// tag::imports[]
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { BookItem, FilmItem } from "./Item";
import { ItemClient } from "./ItemClient";
// end::imports[]

// tag::clazz[]
@MicronautTest
export class ItemClientTest {

    @Inject
    private client!: ItemClient;

    @Test
    async items(): Promise<void> {
        const [book, film] = await this.client.items();

        Assertions.assertEquals(new BookItem("Excession", 451), book);
        Assertions.assertEquals(new FilmItem("Alien", 117), film);
    }
}
// end::clazz[]
