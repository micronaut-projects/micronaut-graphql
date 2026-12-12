# tag::imports[]
from dataclasses import dataclass

from micronaut.serde.annotation import Serdeable
# end::imports[]


# tag::clazz[]
@Serdeable  # <1>
@dataclass(frozen=True)
class Book:
    id: str
    title: str
    pages: int
# end::clazz[]
