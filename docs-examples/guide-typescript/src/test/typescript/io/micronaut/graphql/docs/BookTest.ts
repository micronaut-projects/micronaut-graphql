// tag::imports[]
import { GraphQLTester } from "java:io.micronaut.graphql.test";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import type { int } from "micronaut";
// end::imports[]

// tag::clazz[]
@Serdeable
export class BookSummary {
    constructor(readonly title: string, readonly pages: int) {
    }
}

@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
export class BookTest {

    @Inject
    private tester!: GraphQLTester;

    @Test
    books(): void {
        this.tester.document("{ books { title pages } }")
            .execute()
            .path("books").entityList(BookSummary).hasSize(2) // <1>
            .satisfies(books => Assertions.assertEquals("Excession", books.get(0).title));
    }

    @Test
    booksByName(): void {
        this.tester.documentName("books") // <2>
            .variable("first", 1)
            .execute()
            .path("books[0].title").entity(JavaString).isEqualTo("Excession");
    }
}
// end::clazz[]
