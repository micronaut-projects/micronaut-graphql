# tag::imports[]
from dataclasses import dataclass
from typing import Annotated

from micronaut.core.annotation import Introspected
from org.jspecify.annotations import NonNull
# end::imports[]


# tag::clazz[]
@Introspected
@dataclass(frozen=True)
class Novel:
    """A published novel.

    Novels are immutable.
    """

    title: Annotated[str, NonNull]
    """the title, such as `"Dune"`"""
# end::clazz[]
