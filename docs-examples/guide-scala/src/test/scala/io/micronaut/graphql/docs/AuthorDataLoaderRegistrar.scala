package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.context.annotation.Requires
import io.micronaut.graphql.{DataLoaderRegistrar, GraphQLRequest}
import jakarta.inject.Singleton
import org.dataloader.{BatchLoader, DataLoaderFactory, DataLoaderRegistry}

import java.util.concurrent.CompletableFuture
import scala.jdk.CollectionConverters.*
// end::imports[]

@Requires(property = "spec.name", value = "AuthorDataLoaderRegistrarTest")
// tag::clazz[]
@Singleton
class AuthorDataLoaderRegistrar extends DataLoaderRegistrar:

  private val authors = Map(
    "banks" -> Author("banks", "Iain M. Banks"),
    "leckie" -> Author("leckie", "Ann Leckie")
  )

  override def registerDataLoaders(registry: DataLoaderRegistry, request: GraphQLRequest): Unit =
    val authorsById: BatchLoader[String, Author] = ids =>
      CompletableFuture.completedFuture(ids.asScala.map(id => authors.get(id).orNull).asJava)
    registry.register("authorById", DataLoaderFactory.newDataLoader(authorsById))
// end::clazz[]
