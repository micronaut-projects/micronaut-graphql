package io.micronaut.graphql.docs

// tag::imports[]
import graphql.GraphQL
import graphql.schema.idl.{RuntimeWiring, SchemaGenerator, SchemaParser}
import io.micronaut.context.annotation.{Bean, Factory}
import io.micronaut.core.io.ResourceResolver
import jakarta.inject.Singleton

import java.io.InputStreamReader
import java.nio.charset.StandardCharsets.UTF_8
import scala.util.Using
// end::imports[]

// tag::clazz[]
@Factory // <1>
class GraphQLFactory:

  @Bean
  @Singleton
  def graphQL(resourceResolver: ResourceResolver, helloDataFetcher: HelloDataFetcher): GraphQL = // <2>

    // Parse the schema.
    val schema = resourceResolver.getResourceAsStream("classpath:schema.graphqls").orElseThrow()
    val typeRegistry = Using.resource(InputStreamReader(schema, UTF_8))(SchemaParser().parse(_))

    // Create the runtime wiring.
    val runtimeWiring = RuntimeWiring.newRuntimeWiring()
      .`type`("Query", typeWiring => typeWiring.dataFetcher("hello", helloDataFetcher))
      .build()

    // Create the executable schema.
    val graphQLSchema = SchemaGenerator().makeExecutableSchema(typeRegistry, runtimeWiring)

    // Return the GraphQL bean.
    GraphQL.newGraphQL(graphQLSchema).build()
// end::clazz[]
