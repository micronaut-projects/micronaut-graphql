package io.micronaut.graphql.docs

// tag::imports[]
import graphql.schema.{DataFetcher, DataFetchingEnvironment}
import jakarta.inject.Singleton
// end::imports[]

// tag::clazz[]
@Singleton
class HelloDataFetcher extends DataFetcher[String]:

  override def get(env: DataFetchingEnvironment): String =
    val name = Option(env.getArgument[String]("name")).filterNot(_.isBlank).getOrElse("World")
    s"Hello $name!"
// end::clazz[]
