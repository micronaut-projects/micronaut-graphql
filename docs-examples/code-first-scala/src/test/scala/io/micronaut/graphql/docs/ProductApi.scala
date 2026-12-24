package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.graphql.annotation.{GraphQLApi, GraphQLDirectiveDefinition, GraphQLId, Query}
import org.jspecify.annotations.NonNull

import java.util.Optional
import scala.jdk.OptionConverters.*
// end::imports[]

// tag::clazz[]
@GraphQLApi
@GraphQLDirectiveDefinition("directive @key(fields: String!) repeatable on OBJECT | INTERFACE")
class ProductApi:

  private val products = Map("1" -> Product("1", "Kettle"))

  @Query
  def product(@GraphQLId @NonNull id: String): Optional[Product] = products.get(id).toJava
// end::clazz[]
