# tag::imports[]
from micronaut.graphql.annotation import GraphQLApi

from .Book import Book
from .ShelfContract import ShelfContract
# end::imports[]


# tag::clazz[]
@GraphQLApi
class ShelfApi(ShelfContract):

    def shelf(self, limit: int | None) -> list[Book]:  # <1>
        shelf = [Book("3", "Provenance", 447, "leckie")]
        return shelf if limit is None else shelf[:limit]

    def label(self, book: Book, upper: bool | None) -> str:
        return book.title.upper() if upper else book.title
# end::clazz[]
