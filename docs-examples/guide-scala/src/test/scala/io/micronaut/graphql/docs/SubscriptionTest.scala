package io.micronaut.graphql.docs

import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@MicronautTest
class SubscriptionTest @Inject() (tester: GraphQLTester):

  @Test
  def ticks(): Unit =
    // tag::subscription[]
    val responses = tester.document("subscription { ticks }")
      .executeSubscription()
      .take(3)
    // end::subscription[]
    assertEquals(3, responses.size)
    responses.get(2).path("ticks").entity(classOf[Integer]).isEqualTo(3)
