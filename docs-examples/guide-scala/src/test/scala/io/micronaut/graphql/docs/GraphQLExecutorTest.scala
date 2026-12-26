package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.graphql.{GraphQLExecutor, GraphQLRequest}
// end::imports[]
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

import scala.compiletime.uninitialized

@MicronautTest
class GraphQLExecutorTest:

  // tag::executor[]
  @Inject
  var executor: GraphQLExecutor = uninitialized

  // end::executor[]
  @Test
  def executesARequest(): Unit =
    // tag::execute[]
    val result = executor.execute(GraphQLRequest.builder("{ books { title } }").build())
      .toCompletableFuture
      .join()
    // end::execute[]
    val data = result.getData[java.util.Map[String, java.util.List[java.util.Map[String, Object]]]]
    assertEquals("Excession", data.get("books").get(0).get("title"))
