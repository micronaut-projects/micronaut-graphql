package io.micronaut.graphql.docs

// tag::imports[]
import graphql.{ErrorType, GraphQLError}
import io.micronaut.context.annotation.Requires
import io.micronaut.graphql.GraphQLExceptionHandler
import jakarta.inject.Singleton
// end::imports[]

@Requires(property = "spec.name", value = "BookNotFoundHandlerTest")
// tag::clazz[]
@Singleton
class BookNotFoundHandler extends GraphQLExceptionHandler[BookNotFoundException]:

  override def handle(exception: BookNotFoundException, error: GraphQLError): GraphQLError =
    GraphQLError.newError()
      .message(s"No such book: ${exception.id}")
      .errorType(ErrorType.DataFetchingException)
      .build() // <1>
// end::clazz[]
