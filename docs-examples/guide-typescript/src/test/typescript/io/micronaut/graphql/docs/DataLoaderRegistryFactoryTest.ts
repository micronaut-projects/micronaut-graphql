import { Property, Requires } from "java:io.micronaut.context.annotation";
import {
    BeanCreatedEvent, BeanCreatedEventListener, BeanPreDestroyEvent, BeanPreDestroyEventListener
} from "java:io.micronaut.context.event";
import { OneObject } from "java:io.micronaut.context.typescript";
import { GraphQLTester } from "java:io.micronaut.graphql.test";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
import { ScheduledDataLoaderRegistry } from "java:org.dataloader.registries";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import type { int } from "micronaut";

@Singleton
@OneObject
@Requires({ property: "spec.name", value: "DataLoaderRegistryFactoryTest" })
export class Registries implements BeanCreatedEventListener<ScheduledDataLoaderRegistry>,
    BeanPreDestroyEventListener<ScheduledDataLoaderRegistry> {
    private createdCount = 0;
    private closedCount = 0;

    onCreated(event: BeanCreatedEvent<ScheduledDataLoaderRegistry>): ScheduledDataLoaderRegistry {
        this.createdCount++;
        return event.getBean();
    }

    onPreDestroy(event: BeanPreDestroyEvent<ScheduledDataLoaderRegistry>): ScheduledDataLoaderRegistry {
        this.closedCount++;
        return event.getBean();
    }

    created(): int {
        return this.createdCount;
    }

    closed(): int {
        return this.closedCount;
    }
}

@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
@Property({ name: "spec.name", value: "DataLoaderRegistryFactoryTest" })
export class DataLoaderRegistryFactoryTest {

    @Inject
    private tester!: GraphQLTester;

    @Inject
    private registries!: Registries;

    @Test
    eachOperationHasARegistryOfItsOwnClosedWhenItEnds(): void {
        const created = this.registries.created();
        const closed = this.registries.closed();

        for (let i = 0; i < 2; i++) {
            this.tester.document("{ books { title author { name } } }")
                .execute()
                .path("books[0].author.name").entity(JavaString).isEqualTo("Iain M. Banks");
        }

        Assertions.assertEquals(created + 2, this.registries.created());
        Assertions.assertEquals(closed + 2, this.registries.closed());
    }
}
