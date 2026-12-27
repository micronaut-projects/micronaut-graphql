package io.micronaut.graphql.docs

import io.micronaut.context.annotation.{Property, Requires}
import io.micronaut.context.event.{BeanCreatedEvent, BeanCreatedEventListener, BeanPreDestroyEvent, BeanPreDestroyEventListener}
import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.{Inject, Singleton}
import org.dataloader.registries.ScheduledDataLoaderRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

import java.util.concurrent.atomic.AtomicInteger

@MicronautTest
@Property(name = "spec.name", value = "DataLoaderRegistryFactoryTest")
class DataLoaderRegistryFactoryTest @Inject() (tester: GraphQLTester, registries: Registries):

  @Test
  def eachOperationHasARegistryOfItsOwnClosedWhenItEnds(): Unit =
    val created = registries.created.get
    val closed = registries.closed.get

    for _ <- 1 to 2 do
      tester.document("{ books { title author { name } } }")
        .execute()
        .path("books[0].author.name").entity(classOf[String]).isEqualTo("Iain M. Banks")

    assertEquals(created + 2, registries.created.get)
    assertEquals(closed + 2, registries.closed.get)

/** Counts the registries created and closed. */
@Singleton
@Requires(property = "spec.name", value = "DataLoaderRegistryFactoryTest")
class Registries
  extends BeanCreatedEventListener[ScheduledDataLoaderRegistry], BeanPreDestroyEventListener[ScheduledDataLoaderRegistry]:

  val created = AtomicInteger()
  val closed = AtomicInteger()

  override def onCreated(event: BeanCreatedEvent[ScheduledDataLoaderRegistry]): ScheduledDataLoaderRegistry =
    created.incrementAndGet()
    event.getBean

  override def onPreDestroy(event: BeanPreDestroyEvent[ScheduledDataLoaderRegistry]): ScheduledDataLoaderRegistry =
    closed.incrementAndGet()
    event.getBean
