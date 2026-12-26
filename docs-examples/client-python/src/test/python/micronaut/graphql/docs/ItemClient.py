# tag::imports[]
from example.library import Item
from micronaut.graphql.client.annotation import GraphQLClient, GraphQLOperation
# end::imports[]


# tag::clazz[]
@GraphQLClient("library")
class ItemClient:

    @GraphQLOperation("{ items { ... on Book { title pages } ... on Film { title minutes } } }")
    def items(self) -> list[Item]: ...
# end::clazz[]
