# tag::imports[]
from dataclasses import dataclass
from typing import Annotated

from micronaut.graphql.annotation import GraphQLName
from micronaut.serde.annotation import Serdeable
# end::imports[]


# tag::clazz[]
@Serdeable
@dataclass(frozen=True)
class BookInput:
    title: str
    pages: int
    author_id: Annotated[str, GraphQLName("authorId")]
# end::clazz[]
