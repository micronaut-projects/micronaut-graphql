package io.micronaut.graphql.docs

import io.micronaut.context.annotation.Property
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.dataloader.DataLoaderRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@MicronautTest
@Property(name = "spec.name", value = "AuthorDataLoaderRegistrarTest")
class AuthorDataLoaderRegistrarTest @Inject() (registrar: AuthorDataLoaderRegistrar):

  @Test
  def loadsAuthorsFromRegistrar(): Unit =
    val registry = DataLoaderRegistry()
    registrar.registerDataLoaders(registry, GraphQLRequest.builder("{}").build())
    val author = registry.getDataLoader[String, Author]("authorById").load("banks")
    registry.dispatchAllWithCount()
    assertEquals("Iain M. Banks", author.join().name)
