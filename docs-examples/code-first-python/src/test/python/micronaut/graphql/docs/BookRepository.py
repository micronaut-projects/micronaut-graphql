# tag::imports[]
import threading
from datetime import date

from jakarta.inject import Singleton
from micronaut.data.model import Page, Pageable

from .Book import Book
from .Genre import Genre
# end::imports[]


# tag::clazz[]
@Singleton
class BookRepository:
    """The books of the examples, in memory, as a Micronaut Data repository would give them."""

    def __init__(self) -> None:
        self._books: list[Book] = [
            Book("1", "Excession", Genre.SCIENCE_FICTION, date(1996, 1, 1), 120_000),
            Book("2", "Wolf Hall", Genre.HISTORY, date(2009, 4, 30), 900_000),
            Book("3", "Ancillary Justice", Genre.SCIENCE_FICTION, date(2013, 10, 1), 300_000),
        ]
        # allocates an ID and adds the book in one step, so concurrent saves get distinct IDs
        self._lock = threading.Lock()

    def find_all(self) -> list[Book]:
        return list(self._books)

    def find_by_id(self, id: str) -> Book | None:
        return next((book for book in self._books if book.id == id), None)

    def find_page(self, pageable: Pageable) -> Page[Book]:
        offset = pageable.getOffset()
        content = self._books[offset:offset + pageable.getSize()]
        return Page.of(content, pageable, len(self._books))

    def save(self, title: str, genre: Genre | None) -> Book:
        with self._lock:
            book = Book(str(len(self._books) + 1), title, genre, None, 0)
            self._books.append(book)
        return book
# end::clazz[]
