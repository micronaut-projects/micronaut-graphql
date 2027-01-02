import { GraphQLTester } from "java:io.micronaut.graphql.test";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
import { Test } from "java:org.junit.jupiter.api";

@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
export class ShelfApiTest {

    @Inject
    private tester!: GraphQLTester;

    @Test
    theContractBindsTheMethodsOfItsImplementation(): void {
        this.tester.document("{ shelf(first: 1) { label(upper: true) } }")
            .execute()
            .path("shelf[0].label").entity(JavaString).isEqualTo("PROVENANCE");
    }

    @Test
    theArgumentHasTheNameThatTheContractGivesIt(): void {
        this.tester.document("{ shelf(first: 0) { title } }")
            .execute()
            .path("shelf").entityList(JavaString).hasSize(0);
    }
}
