package io.micronaut.graphql.docs

import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Test

@MicronautTest
class ShelfApiTest @Inject() (tester: GraphQLTester):

  @Test
  def theContractBindsTheMethodsOfItsImplementation(): Unit =
    tester.document("{ shelf(first: 1) { label(upper: true) } }")
      .execute()
      .path("shelf[0].label").entity(classOf[String]).isEqualTo("PROVENANCE")

  @Test
  def theArgumentHasTheNameThatTheContractGivesIt(): Unit =
    tester.document("{ shelf(first: 0) { title } }")
      .execute()
      .path("shelf").entityList(classOf[String]).hasSize(0)
