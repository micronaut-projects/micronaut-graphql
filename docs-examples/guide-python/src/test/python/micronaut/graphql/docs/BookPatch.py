# tag::imports[]
from dataclasses import dataclass

from micronaut.graphql.binding import InputValue
from micronaut.serde.annotation import Serdeable
# end::imports[]


# tag::clazz[]
@Serdeable
@dataclass(frozen=True)
class BookPatch:
    title: InputValue[str]
    pages: InputValue[int]
# end::clazz[]
