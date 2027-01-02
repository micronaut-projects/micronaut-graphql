import { Property } from "java:io.micronaut.context.annotation";
import { GraphQLTester } from "java:io.micronaut.graphql.test";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Test } from "java:org.junit.jupiter.api";

@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
@Property({ name: "spec.name", value: "BookNotFoundHandlerTest" })
export class BookNotFoundHandlerTest {

    @Inject
    private tester!: GraphQLTester;

    @Test
    theHandlerReportsTheErrorWithThePathOfTheField(): void {
        this.tester.document('mutation { updateBook(id: "9", patch: {pages: 1}) { title } }')
            .execute()
            .errors()
            .expect(error => error.message() === "No such book: 9"
                && Array.from(error.path()!).join(".") === "updateBook"
                && !error.locations().isEmpty()
                && error.classification() === "DataFetchingException")
            .verify();
    }
}
