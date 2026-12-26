import { Property } from "java:io.micronaut.context.annotation";
import { GraphQLTester } from "java:io.micronaut.graphql.test";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Integer, String as JavaString } from "java:java.lang";
import { Test } from "java:org.junit.jupiter.api";

@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
// the tests see why a mutation is rejected
@Property({ name: "graphql.execution.errors.show-messages-for", value: "java.lang.IllegalArgumentException" })
export class LibraryApiTest {

    @Inject
    private tester!: GraphQLTester;

    @Test
    resolvesTheSchemaWithTheAnnotatedMethods(): void {
        this.tester.document('{ book(id: "1") { title author { name } } }')
            .execute()
            .path("book.author.name").entity(JavaString).isEqualTo("Iain M. Banks");

        this.tester.document('mutation { addBook(input: {title: "Provenance", pages: 447, authorId: "leckie"}) { id author { name } } }')
            .execute()
            .path("addBook.author.name").entity(JavaString).isEqualTo("Ann Leckie");
    }

    @Test
    aBookOfAnUnknownAuthorIsRejected(): void {
        this.tester.document('mutation { addBook(input: {title: "Dune", pages: 412, authorId: "herbert"}) { id } }')
            .execute()
            .errors().expect(error => error.message().includes("No author has the id herbert"))
            .verify();

        this.tester.document("{ books { author { name } } }")
            .execute()
            .path("books[0].author.name").entity(JavaString).isEqualTo("Iain M. Banks");
    }

    @Test
    aNegativeLimitIsRejected(): void {
        this.tester.document("{ books(first: -1) { title } }")
            .execute()
            .errors().expect(error => error.message().includes("first cannot be negative"))
            .verify();
    }

    @Test
    anExplicitNullIsRejected(): void {
        this.tester.document('mutation { updateBook(id: "1", patch: {pages: null}) { pages } }')
            .execute()
            .errors().expect(error => error.message().includes("cannot be null"))
            .verify();

        this.tester.document('{ book(id: "1") { pages } }')
            .execute()
            .path("book.pages").entity(Integer).isEqualTo(451);
    }

    @Test
    anOmittedInputFieldKeepsTheCurrentValue(): void {
        const response = this.tester.document('mutation { updateBook(id: "2", patch: {pages: 400}) { title pages } }')
            .execute();
        response.path("updateBook.title").entity(JavaString).isEqualTo("Ancillary Justice");
        response.path("updateBook.pages").entity(Integer).isEqualTo(400);
    }
}
