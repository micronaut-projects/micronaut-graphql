from graphql import ErrorType, GraphqlErrorBuilder
from graphql.execution import DataFetcherResult
from micronaut.graphql.annotation import GraphQLApi, Query, Subscription
from reactor.core.publisher import Flux


@GraphQLApi
class TestingApi:
    """The fields that the guide's testing examples query: a partial result and a subscription."""

    @Query
    def partial(self) -> DataFetcherResult[str | None]:
        return (DataFetcherResult.newResult()
                .error(GraphqlErrorBuilder.newError()
                       .message("partial failed")
                       .errorType(ErrorType.DataFetchingException)
                       .build())
                .build())

    @Subscription
    def ticks(self) -> Flux[int]:
        return Flux.range(1, 5)
