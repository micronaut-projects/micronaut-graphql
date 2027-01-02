# tag::imports[]
from typing import Annotated

from micronaut.graphql.annotation import GraphQLApi, GraphQLDirectiveDefinition, GraphQLId, Query
from org.jspecify.annotations import NonNull

from .Product import Product
# end::imports[]


# tag::clazz[]
@GraphQLApi
@GraphQLDirectiveDefinition("directive @key(fields: String!) repeatable on OBJECT | INTERFACE")
class ProductApi:

    def __init__(self) -> None:
        self._products = {"1": Product("1", "Kettle")}

    @Query
    def product(self, id: Annotated[str, GraphQLId, NonNull]) -> Product | None:
        return self._products.get(id)
# end::clazz[]
