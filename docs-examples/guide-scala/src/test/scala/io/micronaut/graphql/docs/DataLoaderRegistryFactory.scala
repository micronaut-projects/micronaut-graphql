package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.context.annotation.{Bean, Factory, Prototype, Requires}
import io.micronaut.scheduling.TaskExecutors
import jakarta.inject.Named
import org.dataloader.instrumentation.{ChainedDataLoaderInstrumentation, DataLoaderInstrumentation}
import org.dataloader.registries.ScheduledDataLoaderRegistry

import java.util.concurrent.{ExecutorService, ScheduledExecutorService}
// end::imports[]

@Requires(property = "spec.name", value = "DataLoaderRegistryFactoryTest")
@Factory
class DataLoaderRegistryFactory:

  // tag::registry[]
  @Prototype // <1>
  @Bean(preDestroy = "close") // <2>
  def registry(
    instrumentations: java.util.List[DataLoaderInstrumentation],
    @Named(TaskExecutors.SCHEDULED) scheduler: ExecutorService
  ): ScheduledDataLoaderRegistry =
    ScheduledDataLoaderRegistry.newScheduledRegistry()
      .scheduledExecutorService(scheduler.asInstanceOf[ScheduledExecutorService]) // <3>
      .instrumentation(ChainedDataLoaderInstrumentation(instrumentations))
      // register the data loaders and the dispatch predicate
      .build()
  // end::registry[]
