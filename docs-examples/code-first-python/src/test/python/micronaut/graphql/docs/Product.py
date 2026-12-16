# tag::imports[]
from dataclasses import dataclass
from typing import Annotated

from micronaut.core.annotation import Introspected
from micronaut.graphql.annotation import GraphQLDirective, GraphQLId
from org.jspecify.annotations import NonNull
# end::imports[]


# tag::clazz[]
@Introspected
@GraphQLDirective('@key(fields: "id")')
@dataclass(frozen=True)
class Product:
    id: Annotated[str, GraphQLId, NonNull]
    name: Annotated[str, NonNull]
# end::clazz[]
