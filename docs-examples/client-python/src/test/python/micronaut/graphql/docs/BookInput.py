# tag::imports[]
from dataclasses import dataclass

from micronaut.serde.annotation import Serdeable
# end::imports[]


# tag::clazz[]
@Serdeable
@dataclass(frozen=True)
class BookInput:
    title: str
    pages: int
# end::clazz[]
