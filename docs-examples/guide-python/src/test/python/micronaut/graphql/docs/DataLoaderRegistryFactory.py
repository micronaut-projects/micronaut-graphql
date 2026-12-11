# tag::imports[]
from typing import Annotated

from jakarta.inject import Named
from java.util.concurrent import ScheduledExecutorService
from micronaut.context.annotation import Bean, Factory, Requires
from micronaut.runtime.http.scope import RequestScope
from micronaut.scheduling import TaskExecutors
from org.dataloader.instrumentation import ChainedDataLoaderInstrumentation, DataLoaderInstrumentation
from org.dataloader.registries import ScheduledDataLoaderRegistry
# end::imports[]


@Requires(property="spec.name", value="DataLoaderRegistryFactoryTest")
@Factory
class DataLoaderRegistryFactory:

    # tag::registry[]
    @RequestScope  # <1>
    @Bean(preDestroy="close")  # <2>
    def registry(self, instrumentations: list[DataLoaderInstrumentation],
                 scheduler: Annotated[ScheduledExecutorService, Named(TaskExecutors.SCHEDULED)]
                 ) -> ScheduledDataLoaderRegistry:
        return (ScheduledDataLoaderRegistry.newScheduledRegistry()
                .scheduledExecutorService(scheduler)  # <3>
                .instrumentation(ChainedDataLoaderInstrumentation(instrumentations))
                # register the data loaders and the dispatch predicate
                .build())
    # end::registry[]
