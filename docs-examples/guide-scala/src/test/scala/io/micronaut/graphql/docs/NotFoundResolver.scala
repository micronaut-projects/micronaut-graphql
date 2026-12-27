package io.micronaut.graphql.docs

// tag::imports[]
import graphql.{ErrorType, GraphQLError}
import io.micronaut.graphql.GraphQLExceptionResolver
import jakarta.inject.Singleton
import org.jspecify.annotations.Nullable
// end::imports[]

// tag::clazz[]
@Singleton
class NotFoundResolver extends GraphQLExceptionResolver:

  @Nullable
  override def resolve(exception: Throwable, error: GraphQLError): GraphQLError = exception match
    case _: BookNotFoundException =>
      GraphQLError.newError()
        .message("No such book")
        .path(error.getPath)
        .locations(error.getLocations)
        .errorType(ErrorType.DataFetchingException)
        .build()
    case _ => null // <1>
// end::clazz[]
