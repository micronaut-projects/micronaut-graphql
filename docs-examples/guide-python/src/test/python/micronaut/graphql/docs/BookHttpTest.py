from graphql import ExecutionResult
from jakarta.inject import Singleton
from java.util.concurrent import CompletionStage
from micronaut.context.annotation import Property, Requires
from micronaut.graphql import GraphQLInterceptor, GraphQLRequest
from org.junit.jupiter.api import Assertions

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


@Requires(property="spec.name", value="BookHttpTest")
@Singleton
class HeaderRecorder(GraphQLInterceptor):
    """Records the headers of the last request that BookHttpTest sends, as the server receives them."""

    def __init__(self) -> None:
        self._headers: dict[str, str] = {}

    def intercept(self, request: GraphQLRequest, chain: GraphQLInterceptor.Chain) -> CompletionStage[ExecutionResult]:
        http_request = request.getHttpRequest()
        seen: dict[str, str] = {}
        if http_request is not None:
            for name in ("X-Request-Id", "Accept-Language"):
                value = http_request.getHeaders().get(name)
                if value is not None:
                    seen[name] = value
        self._headers = seen
        return chain.proceed(request)

    def headers(self) -> dict[str, str]:
        return dict(self._headers)


@Property(name="spec.name", value="BookHttpTest")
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

    recorder: Annotated[HeaderRecorder, Inject]

    @Test
    def test_the_headers_reach_the_server(self) -> None:
        self.test_books_with_headers()
        headers = self.recorder.headers()
        Assertions.assertEquals(2, len(headers))
        Assertions.assertEquals("123", headers.get("X-Request-Id"))
        Assertions.assertEquals("en", headers.get("Accept-Language"))
