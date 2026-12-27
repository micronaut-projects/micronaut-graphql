# tag::imports[]
from micronaut.graphql.client.annotation import GraphQLClient, GraphQLOperation

from .EpochSeconds import EpochSeconds
# end::imports[]


# tag::clazz[]
@GraphQLClient(value="library", path="/editions/graphql", schema="editions.graphqls")
class EditionClient:

    @GraphQLOperation("query ($after: DateTime!) { nextEdition(after: $after) }")
    def next_edition(self, after: EpochSeconds) -> EpochSeconds: ...
# end::clazz[]
