# tag::imports[]
import threading
from typing import Annotated

from java.lang import IllegalArgumentException
from micronaut.graphql.annotation import Batched, Field, GraphQLApi, Mutation, Query, Source

from .Author import Author
from .Book import Book
from .BookInput import BookInput
from .BookNotFoundException import BookNotFoundException
from .BookPatch import BookPatch
# end::imports[]


# tag::clazz[]
@GraphQLApi  # <1>
class LibraryApi:

    def __init__(self) -> None:
        self._authors = {
            "banks": Author("banks", "Iain M. Banks"),
            "leckie": Author("leckie", "Ann Leckie"),
        }
        self._books = {
            "1": Book("1", "Excession", 451, "banks"),
            "2": Book("2", "Ancillary Justice", 386, "leckie"),
        }
        # allocates an ID and adds the book, or patches it, in one step, so concurrent mutations get
        # distinct IDs and keep each other's changes
        self._lock = threading.Lock()

    @Query  # <2>
    def books(self, first: int | None) -> list[Book]:
        if first is not None and first < 0:
            raise IllegalArgumentException("first cannot be negative")
        books = sorted(self._books.values(), key=lambda book: book.id)
        return books if first is None else books[:first]

    @Query
    def book(self, id: str) -> Book | None:
        return self._books.get(id)

    @Mutation("addBook")
    def add_book(self, input: BookInput) -> Book:  # <3>
        if input.author_id not in self._authors:
            raise IllegalArgumentException(f"No author has the id {input.author_id}")
        with self._lock:
            book = Book(str(len(self._books) + 1), input.title, input.pages, input.author_id)
            self._books[book.id] = book
        return book

    @Field  # <4>
    @Batched
    def author(self, books: Annotated[list[Book], Source]) -> dict[Book, Author]:
        return {book: self._authors[book.author_id] for book in books}
    # end::clazz[]

    # tag::patch[]
    @Mutation("updateBook")
    def update_book(self, id: str, patch: BookPatch) -> Book:
        if patch.title.isNull() or patch.pages.isNull():
            raise IllegalArgumentException("A book's title and pages cannot be null: omit them to keep them")
        with self._lock:
            book = self._books.get(id)
            if book is None:
                raise BookNotFoundException(id)
            updated = Book(id,
                           patch.title.orElse(book.title),  # an omitted value keeps the current one
                           patch.pages.orElse(book.pages),
                           book.author_id)
            self._books[id] = updated
        return updated
    # end::patch[]
