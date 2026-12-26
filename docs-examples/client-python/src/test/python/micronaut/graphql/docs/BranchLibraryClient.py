# tag::clazz[]
from micronaut.graphql.client.annotation import GraphQLClient, GraphQLOperation

from .Book import Book
from .Branch import Branch
from .BranchClientConfiguration import BranchClientConfiguration


@Branch  # <1>
@GraphQLClient(value="library", configuration=BranchClientConfiguration)  # <2>
class BranchLibraryClient:

    @GraphQLOperation("{ books { id title pages } }")
    def books(self) -> list[Book]: ...
# end::clazz[]
