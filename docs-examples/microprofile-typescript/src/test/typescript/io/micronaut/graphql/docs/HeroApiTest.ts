import { GraphQLTester } from "java:io.micronaut.graphql.test";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
import { Test } from "java:org.junit.jupiter.api";

@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
export class HeroApiTest {

    @Inject
    private tester!: GraphQLTester;

    @Test
    theMicroProfileAnnotationsResolveTheSchema(): void {
        this.tester.document("{ allHeroes { name team { name } } }")
            .execute()
            .path("allHeroes[1].team.name").entity(JavaString).isEqualTo("X-Men");

        this.tester.document('{ superhero(name: "Iron Man") { name } }')
            .execute()
            .path("superhero.name").entity(JavaString).isEqualTo("Iron Man");

        this.tester.document("{ greet }")
            .execute()
            .path("greet").entity(JavaString).isEqualTo("Hello, heroes");
    }
}
