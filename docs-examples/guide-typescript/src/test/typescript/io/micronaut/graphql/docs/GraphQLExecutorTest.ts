// tag::imports[]
import { GraphQLExecutor, GraphQLRequest } from "java:io.micronaut.graphql";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import type { JavaList, JavaMap } from "micronaut";
// end::imports[]

@MicronautTest
export class GraphQLExecutorTest {

    // tag::executor[]
    @Inject
    private executor!: GraphQLExecutor;
    // end::executor[]

    @Test
    async executesARequest(): Promise<void> {
        // tag::execute[]
        const result = await this.executor.execute(GraphQLRequest.builder("{ books { title } }").build());
        // end::execute[]
        const data = result.getData<JavaMap<string, JavaList<JavaMap<string, any>>>>()!;
        Assertions.assertEquals("Excession", data.get("books")!.get(0).get("title"));
    }
}
