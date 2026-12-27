package io.micronaut.graphql.docs

// tag::imports[]
import graphql.schema.DataFetchingEnvironment
import graphql.{ErrorType, GraphQLError}
import io.micronaut.context.annotation.Requires
import jakarta.inject.Singleton

import scala.jdk.CollectionConverters.*
// end::imports[]

@Requires(property = "spec.name", value = "BookErrorsTest")
// tag::clazz[]
@Singleton
class BookErrors:

  @io.micronaut.graphql.annotation.GraphQLError // <1>
  def notFound(exception: BookNotFoundException, environment: DataFetchingEnvironment): GraphQLError =
    GraphQLError.newError()
      .message(s"No book ${environment.getArgument[String]("id")}")
      .errorType(ErrorType.DataFetchingException)
      .build()

  @io.micronaut.graphql.annotation.GraphQLError
  def invalid(exception: InvalidBookException): java.util.List[GraphQLError] = // <2>
    exception.violations.map(violation => GraphQLError.newError().message(violation).build()).asJava
// end::clazz[]
