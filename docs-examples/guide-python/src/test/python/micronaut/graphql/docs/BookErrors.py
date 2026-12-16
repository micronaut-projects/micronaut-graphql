# tag::imports[]
import micronaut.graphql.annotation
from graphql import ErrorType, GraphQLError
from graphql.schema import DataFetchingEnvironment
from jakarta.inject import Singleton
from micronaut.context.annotation import Requires

from .BookNotFoundException import BookNotFoundException
from .InvalidBookException import InvalidBookException
# end::imports[]


@Requires(property="spec.name", value="BookErrorsTest")
# tag::clazz[]
@Singleton
class BookErrors:

    @micronaut.graphql.annotation.GraphQLError  # <1>
    def not_found(self, exception: BookNotFoundException, environment: DataFetchingEnvironment) -> GraphQLError:
        return (GraphQLError.newError()
                .message(f"No book {environment.getArgument('id')}")
                .errorType(ErrorType.DataFetchingException)
                .build())

    @micronaut.graphql.annotation.GraphQLError
    def invalid(self, exception: InvalidBookException) -> list[GraphQLError]:  # <2>
        return [GraphQLError.newError().message(violation).build() for violation in exception.violations]
# end::clazz[]
