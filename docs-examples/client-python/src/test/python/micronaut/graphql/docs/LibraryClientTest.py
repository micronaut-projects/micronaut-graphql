# tag::imports[]
from typing import Annotated

from jakarta.inject import Inject
from java.time import Duration
from micronaut.graphql.client import GraphQLClientException
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Assertions, Test
from reactor.core.publisher import Flux

from .Book import Book
from .BookInput import BookInput
from .BranchFilter import BranchFilter
from .BranchLibraryClient import BranchLibraryClient
from .LibraryClient import LibraryClient
from .OperationFilter import OperationFilter
# end::imports[]


# tag::clazz[]
@MicronautTest
class LibraryClientTest:

    client: Annotated[LibraryClient, Inject]  # <1>

    @Test
    def test_books(self) -> None:
        assert self.client.books()[0] == Book("1", "Excession", 451)
        assert self.client.book("2").title == "Ancillary Justice"
        assert self.client.book("42") is None
    # end::clazz[]

    branch_client: Annotated[BranchLibraryClient, Inject]
    branch_filter: Annotated[BranchFilter, Inject]

    @Test
    def test_filter_of_one_client(self) -> None:
        before = self.branch_filter.requests.get()
        self.client.books()
        self.branch_client.books()
        assert self.branch_filter.requests.get() == before + 1

    operation_filter: Annotated[OperationFilter, Inject]

    @Test
    def test_filter_reads_the_operation(self) -> None:
        self.operation_filter.operations.clear()
        self.branch_client.books()
        assert list(self.operation_filter.operations) == ["query anonymous"]

    @Test
    def test_book_by_id(self) -> None:
        assert self.client.book_by_id("1").title == "Excession"
        assert self.client.title("1") == "Excession"

    @Test
    def test_add_book(self) -> None:
        book = self.client.add_book(BookInput("Leviathan Wakes", 592))
        assert self.client.book(book.id).title == "Leviathan Wakes"

    @Test
    def test_asynchronous(self) -> None:
        assert self.client.books_async().get()[0].title == "Excession"

    @Test
    def test_errors(self) -> None:
        # tag::errors[]
        response = self.client.books_of_closed_library()  # <1>
        assert response.errors()[0].pathString() == "closed"
        assert response.data()[0].title == "Excession"
        # end::errors[]

    @Test
    def test_exception(self) -> None:
        # tag::exception[]
        e = Assertions.assertThrows(GraphQLClientException,
                                    lambda: self.client.books_of_closed_library_or_fail())  # <1>
        assert e.getErrors()[0].pathString() == "closed"
        # end::exception[]

    @Test
    def test_subscription(self) -> None:
        # tag::subscription[]
        ticks = (Flux.from_(self.client.ticks(3))
                 .collectList()
                 .block(Duration.ofSeconds(10)))
        assert list(ticks) == [1, 2, 3]
        # end::subscription[]
