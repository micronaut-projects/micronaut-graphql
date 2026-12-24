package io.micronaut.graphql.docs

import io.micronaut.context.annotation.Property
import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

@MicronautTest
@Property(name = "spec.name", value = "TenantInterceptorTest")
class TenantInterceptorTest @Inject() (tester: GraphQLTester):

  @Test
  def aRequestWithATenantIsExecuted(): Unit =
    tester.document("{ books { title } }").extension("tenant", "acme").executeAndVerify()

  @Test
  def aRequestWithoutATenantIsRejected(): Unit =
    assertThrows(classOf[IllegalStateException], () => tester.document("{ books { title } }").execute())
