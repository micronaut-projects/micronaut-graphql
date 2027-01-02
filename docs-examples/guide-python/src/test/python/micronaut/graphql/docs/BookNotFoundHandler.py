# tag::imports[]
from graphql import ErrorType, GraphQLError
from jakarta.inject import Singleton
from micronaut.context.annotation import Requires
from micronaut.graphql import GraphQLExceptionHandler

from .BookNotFoundException import BookNotFoundException
# end::imports[]


@Requires(property="spec.name", value="BookNotFoundHandlerTest")
# tag::clazz[]
@Singleton
class BookNotFoundHandler(GraphQLExceptionHandler[BookNotFoundException]):

    def handle(self, exception: BookNotFoundException, error: GraphQLError) -> GraphQLError:
        return (GraphQLError.newError()
                .message(f"No such book: {exception.id}")
                .errorType(ErrorType.DataFetchingException)
                .build())  # <1>
# end::clazz[]
