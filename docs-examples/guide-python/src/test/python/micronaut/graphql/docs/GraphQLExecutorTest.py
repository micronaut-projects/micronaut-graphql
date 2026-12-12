from typing import Annotated

# tag::imports[]
from graphql import ExecutionResult
from micronaut.graphql import GraphQLExecutor, GraphQLRequest
# end::imports[]
from jakarta.inject import Inject
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test


@MicronautTest
class GraphQLExecutorTest:

    # tag::executor[]
    executor: Annotated[GraphQLExecutor, Inject]

    # end::executor[]
    @Test
    def test_executes_a_request(self) -> None:
        # tag::execute[]
        result: ExecutionResult = (self.executor.execute(GraphQLRequest.builder("{ books { title } }").build())
                                   .toCompletableFuture()
                                   .join())
        # end::execute[]
        data = result.getData()
        assert data.get("books").get(0).get("title") == "Excession"
