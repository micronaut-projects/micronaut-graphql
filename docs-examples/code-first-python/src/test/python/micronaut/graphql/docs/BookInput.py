# tag::imports[]
from dataclasses import dataclass
from typing import Annotated

from micronaut.serde.annotation import Serdeable
from org.jspecify.annotations import NonNull

from .Genre import Genre
# end::imports[]


# tag::clazz[]
@Serdeable
@dataclass(frozen=True)
class BookInput:
    title: Annotated[str, NonNull]
    genre: Genre | None
# end::clazz[]
