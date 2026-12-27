package io.micronaut.graphql.docs

import graphql.execution.DataFetcherResult
import graphql.{ErrorType, GraphqlErrorBuilder}
import io.micronaut.graphql.annotation.{GraphQLApi, Query, Subscription}
import org.jspecify.annotations.Nullable
import reactor.core.publisher.Flux

/** The fields the examples of the testing and errors pages use. */
@GraphQLApi
class TestingApi:

  @Query
  def partial(): DataFetcherResult[String @Nullable] =
    val error = GraphqlErrorBuilder.newError()
      .message("partial failed")
      .errorType(ErrorType.DataFetchingException)
      .build()
    DataFetcherResult.newResult[String]().error(error).build()

  @Query
  @Nullable
  def invalidBook(): Book = throw InvalidBookException(Seq("The title is blank", "The pages are negative"))

  @Subscription
  def ticks(): Flux[Integer] = Flux.range(1, 5)
