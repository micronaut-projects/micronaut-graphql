import { Pageable } from "java:io.micronaut.data.model";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Integer } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { BookRepository } from "./BookRepository";

@MicronautTest
export class BookRepositoryTest {

    constructor(private readonly repository: BookRepository) {
    }

    @Test
    aPageFarPastTheEndIsEmpty(): void {
        // the offset of this page does not fit in an int
        Assertions.assertTrue(this.repository.findPage(Pageable.from(Integer.MAX_VALUE, 10)).getContent().isEmpty());
    }

    @Test
    eachSaveGetsAnIdOfItsOwn(): void {
        Assertions.assertNotEquals(this.repository.save("Book", null).id, this.repository.save("Book", null).id);
    }
}
