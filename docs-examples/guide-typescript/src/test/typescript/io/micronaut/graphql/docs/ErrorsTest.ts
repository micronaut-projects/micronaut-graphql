import { GraphQLTester } from "java:io.micronaut.graphql.test";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
export class ErrorsTest {

    @Inject
    private tester!: GraphQLTester;

    @Test
    errors(): void {
        // tag::errors[]
        this.tester.document("{ books { title } partial }")
            .execute()
            .errors()
            .expect(error => error.message() === "partial failed") // <1>
            .filter(error => error.classification() === "DataFetchingException") // <2>
            .path("books").hasValue();

        this.tester.document("{ nope }")
            .execute()
            .errors()
            .satisfy(errors => Assertions.assertEquals("ValidationError", errors.get(0).classification())); // <3>

        this.tester.document("{ books { title } }").executeAndVerify(); // <4>
        // end::errors[]
    }

    @Test
    resolvedError(): void {
        this.tester.document('mutation { updateBook(id: "9", patch: {pages: 1}) { title } }')
            .execute()
            .errors()
            .expect(error => error.message() === "No such book")
            .verify();
    }
}
