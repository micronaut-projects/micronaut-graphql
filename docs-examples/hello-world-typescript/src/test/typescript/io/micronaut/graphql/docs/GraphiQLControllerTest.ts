import { GraphiQLController } from "java:io.micronaut.graphql";
import { BeanContext } from "java:io.micronaut.context";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest({ startApplication: false })
export class GraphiQLControllerTest {

    @Inject
    private beanContext!: BeanContext;

    @Test
    beanOfTypeGraphiQLControllerExists(): void {
        Assertions.assertTrue(this.beanContext.containsBean(GraphiQLController));
    }
}
