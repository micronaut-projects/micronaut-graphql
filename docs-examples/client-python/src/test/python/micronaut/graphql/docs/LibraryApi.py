from micronaut.graphql.annotation import GraphQLApi, Mutation, Query, Subscription
from org.reactivestreams import Publisher
from reactor.core.publisher import Flux

from .Book import Book
from .BookInput import BookInput
from .Film import Film


@GraphQLApi
class LibraryApi:
    """The service that the client calls, in the same application for the tests."""

    def __init__(self) -> None:
        self._books = {
            "1": Book("1", "Excession", 451),
            "2": Book("2", "Ancillary Justice", 386),
        }

    @Query
    def books(self) -> list[Book]:
        return sorted(self._books.values(), key=lambda book: book.id)

    @Query
    def book(self, id: str) -> Book | None:
        return self._books.get(id)

    @Query
    def closed(self) -> str | None:
        raise RuntimeError("The library is closed")

    @Query
    def items(self) -> list[object]:
        return [Book("1", "Excession", 451), Film("Alien", 117)]

    @Mutation("addBook")
    def add_book(self, input: BookInput) -> Book:
        book = Book(str(len(self._books) + 1), input.title, input.pages)
        self._books[book.id] = book
        return book

    @Subscription
    def ticks(self, count: int) -> Publisher[int]:
        return Flux.range(1, count)
