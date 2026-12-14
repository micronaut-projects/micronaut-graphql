# tag::imports[]
from typing import Annotated

from jakarta.inject import Inject
from micronaut.graphql.test import GraphQLTester, HttpGraphQLTransport
from micronaut.http.client import HttpClient
from micronaut.http.client.annotation import Client
from micronaut.json import JsonMapper
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test
# end::imports[]


# tag::clazz[]
@MicronautTest
class BookHttpTest:

    client: Annotated[HttpClient, Inject, Client("/")]
    json_mapper: Annotated[JsonMapper, Inject]

    @Test
    def test_books(self) -> None:
        tester = GraphQLTester.create(HttpGraphQLTransport(self.client, "/graphql", self.json_mapper), self.json_mapper)
        tester.document("{ books { title } }").executeAndVerify()
    # end::clazz[]

    # tag::headers[]
    @Test
    def test_books_with_headers(self) -> None:
        tester = GraphQLTester.create(HttpGraphQLTransport(self.client, "/graphql", self.json_mapper), self.json_mapper)
        (tester.document("{ books { title } }")
            .header("X-Request-Id", "123")
            .headers({"Accept-Language": "en"})
            .executeAndVerify())
    # end::headers[]
