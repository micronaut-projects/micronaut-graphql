from graphql import ErrorType, GraphqlErrorBuilder
from graphql.execution import DataFetcherResult
from micronaut.graphql.annotation import GraphQLApi, Query, Subscription
from reactor.core.publisher import Flux

from .Book import Book
from .InvalidBookException import InvalidBookException


@GraphQLApi
class TestingApi:
    """The fields that the guide's testing and errors examples query: a partial result, a failing field and a subscription."""

    @Query
    def partial(self) -> DataFetcherResult[str | None]:
        return (DataFetcherResult.newResult()
                .error(GraphqlErrorBuilder.newError()
                       .message("partial failed")
                       .errorType(ErrorType.DataFetchingException)
                       .build())
                .build())

    @Query("invalidBook")
    def invalid_book(self) -> Book | None:
        raise InvalidBookException(["The title is blank", "The pages are negative"])

    @Subscription
    def ticks(self) -> Flux[int]:
        return Flux.range(1, 5)
