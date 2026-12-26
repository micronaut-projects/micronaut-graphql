# tag::imports[]
from typing import Annotated

from java.lang import IllegalArgumentException
from micronaut.graphql.annotation import Argument, Batched, ContextValue, Field, GraphQLApi, GraphQLDeprecated, GraphQLDescription, GraphQLId, Mutation, Query, Source
from micronaut.graphql.pagination import Connection, DataConnections
from org.jspecify.annotations import NonNull

from .Book import Book
from .BookInput import BookInput
from .BookRepository import BookRepository
from .Genre import Genre
# end::imports[]
# the novels resolver, which the quick start leaves out, returns the novels of a later section
from .Novel import Novel


# tag::clazz[]
@GraphQLApi
class CatalogApi:

    def __init__(self, book_repository: BookRepository) -> None:
        self._book_repository = book_repository

    @Query
    @GraphQLDescription("Lists the books, of one genre if given")
    def books(self, genre: Genre | None) -> Annotated[list[Annotated[Book, NonNull]], NonNull]:
        return [book for book in self._book_repository.find_all() if genre is None or book.genre == genre]

    @Query
    def book(self, id: Annotated[str, GraphQLId, NonNull]) -> Book | None:
        return self._book_repository.find_by_id(id)

    # tag::page[]
    @Query("bookPage")
    def book_page(self, first: int | None, after: str | None) -> Annotated[Connection[Book], NonNull]:
        pageable = DataConnections.pageable(first, after)
        return DataConnections.of(self._book_repository.find_page(pageable))
    # end::page[]

    @Mutation("addBook")
    def add_book(self, input: Annotated[BookInput, NonNull]) -> Annotated[Book, NonNull]:
        return self._book_repository.save(input.title, input.genre)

    @Field
    def summary(self, book: Annotated[Book, Source]) -> Annotated[str, NonNull]:
        return f"{book.title} ({book.sold} sold)"
# end::clazz[]

    # tag::features[]
    @Query("recentBooks")
    @GraphQLDeprecated("Use books instead")
    def recent_books(self, limit: Annotated[int, Argument(defaultValue="2")],
                     tenant: Annotated[str | None, ContextValue]) -> Annotated[list[Annotated[Book, NonNull]], NonNull]:
        if limit < 0:
            raise IllegalArgumentException("limit cannot be negative")
        return self._book_repository.find_all()[:limit]

    @Field(type="Book")
    def label(self, book: Annotated[Book, Source]) -> Annotated[str, NonNull]:
        return book.title
    # end::features[]

    # tag::batched[]
    @Field("salesRank")
    @Batched(maxBatchSize=50)
    def sales_rank(self, books: Annotated[list[Book], Source]) -> dict[Book, int]:
        by_sales = sorted(self._book_repository.find_all(), key=lambda book: book.sold, reverse=True)
        return {book: by_sales.index(book) + 1 for book in books}
    # end::batched[]

    @Query
    def novels(self) -> Annotated[list[Annotated[Novel, NonNull]], NonNull]:
        return [Novel("Dune")]
