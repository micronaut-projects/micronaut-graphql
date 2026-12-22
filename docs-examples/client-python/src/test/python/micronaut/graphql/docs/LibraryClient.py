# tag::imports[]
from typing import Annotated

from java.util.concurrent import CompletableFuture
from micronaut.graphql.client import GraphQLResponse
from micronaut.graphql.client.annotation import GraphQLClient, GraphQLOperation, GraphQLPath, GraphQLVariable
from org.reactivestreams import Publisher

from .Book import Book
from .BookInput import BookInput
# end::imports[]


# tag::clazz[]
@GraphQLClient("library")  # <1>
class LibraryClient:

    @GraphQLOperation("{ books { id title pages } }")  # <2>
    def books(self) -> list[Book]: ...

    @GraphQLOperation("query ($id: ID!) { book(id: $id) { id title pages } }")  # <3>
    def book(self, id: str) -> Book | None: ...
    # end::clazz[]

    # tag::document[]
    @GraphQLOperation(documentName="bookById")  # <1>
    def book_by_id(self, book_id: Annotated[str, GraphQLVariable("id")]) -> Book | None: ...  # <2>
    # end::document[]

    # tag::path[]
    @GraphQLOperation("query ($id: ID!) { book(id: $id) { title } }")
    @GraphQLPath("book.title")
    def title(self, id: str) -> str | None: ...
    # end::path[]

    # tag::mutation[]
    @GraphQLOperation("mutation ($input: BookInput!) { addBook(input: $input) { id title pages } }")
    def add_book(self, input: BookInput) -> Book: ...
    # end::mutation[]

    # tag::response[]
    @GraphQLOperation("{ closed books { id title pages } }")
    @GraphQLPath("books")
    def books_of_closed_library_or_fail(self) -> list[Book]: ...  # <1>

    @GraphQLOperation("{ closed books { id title pages } }")
    @GraphQLPath("books")
    def books_of_closed_library(self) -> GraphQLResponse[list[Book]]: ...  # <2>
    # end::response[]

    # tag::async[]
    @GraphQLOperation("{ books { id title pages } }")
    def books_async(self) -> CompletableFuture[list[Book]]: ...
    # end::async[]

    # tag::subscription[]
    @GraphQLOperation("subscription ($count: Int!) { ticks(count: $count) }")
    def ticks(self, count: int) -> Publisher[int]: ...
    # end::subscription[]
