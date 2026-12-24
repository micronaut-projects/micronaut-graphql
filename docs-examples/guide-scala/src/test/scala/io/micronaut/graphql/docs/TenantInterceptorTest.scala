package io.micronaut.graphql.docs

import io.micronaut.context.annotation.Property
import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.{assertEquals, assertThrows, fail}
import org.junit.jupiter.api.Test

@MicronautTest
@Property(name = "spec.name", value = "TenantInterceptorTest")
class TenantInterceptorTest @Inject() (tester: GraphQLTester):

  @Test
  def aRequestWithATenantIsExecuted(): Unit =
    tester.document("{ books { title } }").extension("tenant", "acme").executeAndVerify()

  @Test
  def aRequestWithoutATenantIsRejected(): Unit =
    val failure = assertThrows(classOf[IllegalStateException], () => tester.document("{ books { title } }").execute())
    failure.getCause match
      case cause: HttpStatusException => assertEquals(HttpStatus.BAD_REQUEST, cause.getStatus)
      case cause => fail("Not rejected by the interceptor", cause)
