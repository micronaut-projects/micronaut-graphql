import { Property } from "java:io.micronaut.context.annotation";
import { GraphQLTester } from "java:io.micronaut.graphql.test";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { List } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
@Property({ name: "spec.name", value: "BookErrorsTest" })
export class BookErrorsTest {

    @Inject
    private tester!: GraphQLTester;

    @Test
    aMethodTakesTheEnvironmentOfTheFieldThatFailed(): void {
        this.tester.document('mutation { updateBook(id: "9", patch: {pages: 1}) { title } }')
            .execute()
            .errors()
            .expect(error => error.message() === "No book 9"
                && Array.from(error.path()!).join(".") === "updateBook"
                && error.classification() === "DataFetchingException")
            .verify();
    }

    @Test
    aMethodReturnsSeveralErrors(): void {
        this.tester.document("{ invalidBook { title } }")
            .execute()
            .errors()
            .satisfy(errors => {
                Assertions.assertEquals("The title is blank;The pages are negative",
                    Array.from(errors, error => error.message()).join(";"));
                for (const error of errors) {
                    Assertions.assertEquals(List.of("invalidBook"), error.path());
                    Assertions.assertEquals(1, error.locations().size());
                }
            });
    }
}
