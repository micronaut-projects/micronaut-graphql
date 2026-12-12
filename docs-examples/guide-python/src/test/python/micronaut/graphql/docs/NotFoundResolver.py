# tag::imports[]
from graphql import ErrorType, GraphQLError
from jakarta.inject import Singleton
from java.lang import Throwable
from micronaut.graphql import GraphQLExceptionResolver

from .BookNotFoundException import BookNotFoundException
# end::imports[]


# tag::clazz[]
@Singleton
class NotFoundResolver(GraphQLExceptionResolver):

    def resolve(self, exception: Throwable, error: GraphQLError) -> GraphQLError | None:
        if isinstance(exception, BookNotFoundException):
            return (GraphQLError.newError()
                    .message("No such book")
                    .path(error.getPath())
                    .locations(error.getLocations())
                    .errorType(ErrorType.DataFetchingException)
                    .build())
        return None  # <1>
# end::clazz[]
