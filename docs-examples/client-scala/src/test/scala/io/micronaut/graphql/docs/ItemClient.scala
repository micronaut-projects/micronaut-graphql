package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.graphql.client.annotation.{GraphQLClient, GraphQLOperation}
// end::imports[]

// tag::clazz[]
@GraphQLClient("library")
trait ItemClient:

  @GraphQLOperation("{ items { ... on Book { title pages } ... on Film { title minutes } } }")
  def items(): java.util.List[Item]
// end::clazz[]
