# tag::imports[]
from dataclasses import dataclass
from typing import Annotated

from jakarta.annotation.security import RolesAllowed
from micronaut.core.annotation import Introspected
# end::imports[]


# tag::clazz[]
@Introspected
@dataclass(frozen=True)
class Account:
    owner: str
    balance: Annotated[int | None, RolesAllowed("ADMIN")]  # <1>
# end::clazz[]
