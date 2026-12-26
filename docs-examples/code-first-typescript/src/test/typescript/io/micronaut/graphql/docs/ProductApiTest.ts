import { ResourceLoader } from "java:io.micronaut.core.io";
import { GraphQLTester } from "java:io.micronaut.graphql.test";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
export class ProductApiTest {

    @Inject
    private tester!: GraphQLTester;

    @Inject
    private resourceLoader!: ResourceLoader;

    @Test
    theDirectivesAreDefinedAndApplied(): void {
        const sdl = this.schema();
        Assertions.assertTrue(sdl.includes("directive @key(fields: String!) repeatable on OBJECT | INTERFACE"), sdl);
        Assertions.assertTrue(sdl.includes('type Product @key(fields: "id") {\n  id: ID!\n  name: String!\n}'), sdl);
    }

    @Test
    theProductIsQueried(): void {
        this.tester.document('{ product(id: "1") { name } }')
            .execute()
            .path("product.name").entity(JavaString).isEqualTo("Kettle");
    }

    private schema(): string {
        const schema = this.resourceLoader.getResourceAsStream("classpath:META-INF/micronaut/graphql/generated/codeFirst/schema.graphqls").get();
        try {
            return new TextDecoder().decode(Uint8Array.from(schema.readAllBytes()));
        } finally {
            schema.close();
        }
    }
}
