# tag::imports[]
from abc import ABC, abstractmethod
from typing import Annotated

from micronaut.graphql.annotation import Argument, Field, Query, Source

from .Book import Book
# end::imports[]


# tag::clazz[]
class ShelfContract(ABC):

    @Query
    @abstractmethod
    def shelf(self, limit: Annotated[int | None, Argument("first")]) -> list[Book]:
        ...

    @Field
    @abstractmethod
    def label(self, book: Annotated[Book, Source], upper: bool | None) -> str:
        ...
# end::clazz[]
