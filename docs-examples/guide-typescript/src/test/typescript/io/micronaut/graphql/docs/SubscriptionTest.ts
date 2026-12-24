import { GraphQLTester } from "java:io.micronaut.graphql.test";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Integer } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
export class SubscriptionTest {

    @Inject
    private tester!: GraphQLTester;

    @Test
    ticks(): void {
        // tag::subscription[]
        const responses = this.tester.document("subscription { ticks }")
            .executeSubscription()
            .take(3);
        // end::subscription[]
        Assertions.assertEquals(3, responses.size());
        responses.get(2).path("ticks").entity(Integer).isEqualTo(3);
    }
}
