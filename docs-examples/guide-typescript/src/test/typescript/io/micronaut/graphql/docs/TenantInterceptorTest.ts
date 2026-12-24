import { Property } from "java:io.micronaut.context.annotation";
import { GraphQLTester } from "java:io.micronaut.graphql.test";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { IllegalStateException } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
@Property({ name: "spec.name", value: "TenantInterceptorTest" })
export class TenantInterceptorTest {

    @Inject
    private tester!: GraphQLTester;

    @Test
    aRequestWithATenantIsExecuted(): void {
        this.tester.document("{ books { title } }").extension("tenant", "acme").executeAndVerify();
    }

    @Test
    aRequestWithoutATenantIsRejected(): void {
        Assertions.assertThrows(IllegalStateException, () => {
            this.tester.document("{ books { title } }").execute();
        });
    }
}
