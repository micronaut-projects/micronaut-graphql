package io.micronaut.graphql.docs

// tag::clazz[]
import io.micronaut.graphql.client.annotation.{GraphQLClient, GraphQLOperation}

@Branch // <1>
@GraphQLClient(value = "library", configuration = classOf[BranchClientConfiguration]) // <2>
trait BranchLibraryClient:

  @GraphQLOperation("{ books { id title pages } }")
  def books(): java.util.List[Book]
// end::clazz[]
