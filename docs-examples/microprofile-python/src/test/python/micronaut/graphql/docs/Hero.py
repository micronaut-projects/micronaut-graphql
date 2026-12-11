# tag::imports[]
from dataclasses import dataclass

from micronaut.serde.annotation import Serdeable
# end::imports[]


# tag::clazz[]
@Serdeable
@dataclass(frozen=True)
class Hero:
    name: str
    team: str
# end::clazz[]
