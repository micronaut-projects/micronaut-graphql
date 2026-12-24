# tag::imports[]
from contextlib import closing

from java.util import Map
from micronaut.context import ApplicationContext
from micronaut.graphql.client.test import GraphQLStubServer
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test

from .LibraryClient import LibraryClient
# end::imports[]


# tag::clazz[]
@MicronautTest(startApplication=False)  # starts the Python runtime
class LibraryClientStubTest:

    @Test
    def test_a_book_of_a_stub_service(self) -> None:
        with closing(GraphQLStubServer.start()) as stub:  # <1>
            url = Map.of("micronaut.http.services.library.url", stub.uri().toString())  # <2>
            with closing(ApplicationContext.run(url)) as context:
                stub.on("BookById").thenData(
                    '{"book": {"id": "1", "title": "Excession", "pages": 451}}')  # <3>

                client = context.getBean(LibraryClient)

                assert client.book_by_id("1").title == "Excession"
                assert stub.requests()[0].variables().get("id") == "1"  # <4>
# end::clazz[]
