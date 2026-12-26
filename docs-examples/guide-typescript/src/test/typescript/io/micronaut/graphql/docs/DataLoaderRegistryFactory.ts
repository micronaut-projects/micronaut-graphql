// tag::imports[]
import { Bean, Factory, Prototype, Requires } from "java:io.micronaut.context.annotation";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { Named } from "java:jakarta.inject";
import { List } from "java:java.util";
import { ExecutorService, ScheduledExecutorService } from "java:java.util.concurrent";
import { ChainedDataLoaderInstrumentation, DataLoaderInstrumentation } from "java:org.dataloader.instrumentation";
import { ScheduledDataLoaderRegistry } from "java:org.dataloader.registries";
// end::imports[]

@Requires({ property: "spec.name", value: "DataLoaderRegistryFactoryTest" })
@Factory
export class DataLoaderRegistryFactory {

    // tag::registry[]
    @Prototype // <1>
    @Bean({ preDestroy: "close" }) // <2>
    registry(instrumentations: DataLoaderInstrumentation[],
             @Named(TaskExecutors.SCHEDULED) scheduler: ExecutorService): ScheduledDataLoaderRegistry {
        return ScheduledDataLoaderRegistry.newScheduledRegistry()
            .scheduledExecutorService(scheduler as ScheduledExecutorService) // <3>
            .instrumentation(new ChainedDataLoaderInstrumentation(List.of(...instrumentations)))
            // register the data loaders and the dispatch predicate
            .build();
    }
    // end::registry[]
}
