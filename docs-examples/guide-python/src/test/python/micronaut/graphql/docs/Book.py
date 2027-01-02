# tag::imports[]
from dataclasses import dataclass

from micronaut.serde.annotation import Serdeable
# end::imports[]


# tag::clazz[]
@Serdeable
@dataclass(frozen=True)
class Book:
    id: str
    title: str
    pages: int
    author_id: str
# end::clazz[]
