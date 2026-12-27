package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.graphql.client.annotation.{GraphQLClient, GraphQLOperation}
// end::imports[]

// tag::clazz[]
@GraphQLClient(value = "library", path = "/editions/graphql", schema = "editions.graphqls")
trait EditionClient:

  @GraphQLOperation("query ($after: DateTime!) { nextEdition(after: $after) }")
  def nextEdition(after: EpochSeconds): EpochSeconds
// end::clazz[]
