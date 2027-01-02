# tag::imports[]
from dataclasses import dataclass
from datetime import date
from typing import Annotated

from micronaut.graphql.annotation import GraphQLDescription, GraphQLId
from micronaut.serde.annotation import Serdeable
from org.jspecify.annotations import NonNull

from .Genre import Genre
# end::imports[]


# tag::clazz[]
@Serdeable
@GraphQLDescription("A published book")
@dataclass(frozen=True)
class Book:
    id: Annotated[str, GraphQLId, NonNull]
    title: Annotated[str, NonNull]
    genre: Genre | None
    published: date | None
    sold: int
# end::clazz[]
